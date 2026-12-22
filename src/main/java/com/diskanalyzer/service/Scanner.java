package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.JournalMark;
import com.diskanalyzer.model.ScanResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.RecursiveTask;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BooleanSupplier;

/** Lists directories in parallel, since most of the time goes into opening them. */
public class Scanner {

    public static final long DEFAULT_MIN_FILE_SIZE = 1024 * 1024;

    private static final Logger log = LoggerFactory.getLogger(Scanner.class);
    private static final long PROGRESS_INTERVAL_NANOS = 100_000_000;
    private static final int PARALLELISM = Math.max(8, Runtime.getRuntime().availableProcessors() * 2);

    @FunctionalInterface
    public interface ProgressListener {
        void onProgress(long files, long bytes, Path current);
    }

    private final long minFileSize;
    private final int parallelism;
    private final boolean useMft;

    public Scanner() {
        this(DEFAULT_MIN_FILE_SIZE);
    }

    public Scanner(long minFileSize) {
        this(minFileSize, PARALLELISM);
    }

    public Scanner(long minFileSize, int parallelism) {
        this(minFileSize, parallelism, true);
    }

    /** With useMft, whole NTFS drives are read from the master file table when admin rights allow. */
    public Scanner(long minFileSize, int parallelism, boolean useMft) {
        this.minFileSize = minFileSize;
        this.parallelism = parallelism;
        this.useMft = useMft;
    }

    public ScanResult scan(Path root, BooleanSupplier cancelled, ProgressListener listener) throws IOException {
        Instant start = Instant.now();
        Path dir = root.toAbsolutePath();
        JournalMark mark = ChangeJournal.markOf(dir);
        if (useMft && MftScanner.supports(dir)) {
            try {
                ScanResult r = new MftScanner(minFileSize).scan(dir, cancelled, listener);
                return new ScanResult(r.root(), r.files(), r.dirs(), r.skipped(), r.startedAt(), r.time(),
                        r.cancelled(), mark);
            } catch (IOException | RuntimeException e) {
                log.warn("Cannot read the MFT of {}, listing folders instead: {}", dir, e.toString());
            }
        }
        BasicFileAttributes attrs;
        try {
            attrs = Files.readAttributes(dir, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            throw new IOException("Cannot read " + root, e);
        }

        Walk walk = new Walk(cancelled, listener);
        FileNode rootNode;
        if (attrs.isDirectory()) {
            rootNode = FileNode.root(dir, attrs.lastModifiedTime().toMillis());
            fill(List.of(rootNode), walk);
        } else {
            rootNode = FileNode.root(dir.getParent() != null ? dir.getParent() : dir, 0);
            rootNode.addFile(dir.getFileName().toString(), attrs.size(), attrs.lastModifiedTime().toMillis());
            rootNode.setTotals(attrs.size(), 1);
            walk.files.increment();
        }

        Duration time = Duration.between(start, Instant.now());
        boolean wasCancelled = cancelled.getAsBoolean();
        long files = walk.files.sum();
        long dirs = walk.dirs.sum();
        int skipped = walk.skipped.intValue();
        log.info("Scan of {} {} in {} ms: {} files, {} dirs, {} skipped",
                root, wasCancelled ? "cancelled" : "finished", time.toMillis(), files, dirs, skipped);
        return new ScanResult(rootNode, files, dirs, skipped, start, time, wasCancelled, mark);
    }

    /** Updates an earlier result, or scans in full if that is not possible. The old tree is reused. */
    public ScanResult rescan(ScanResult old, BooleanSupplier cancelled, ProgressListener listener) throws IOException {
        Path root = old.root().getPath();
        if (!useMft || !MftScanner.supports(root)) {
            try {
                Optional<ScanResult> updated = new IncrementalScan(this).update(old, cancelled);
                if (updated.isPresent()) {
                    return updated.get();
                }
            } catch (IOException e) {
                log.warn("Cannot update the scan of {}: {}", root, e.toString());
            }
        }
        return scan(root, cancelled, listener);
    }

    void fill(List<FileNode> dirs, BooleanSupplier cancelled) {
        fill(dirs, new Walk(cancelled, null));
    }

    private void fill(List<FileNode> dirs, Walk walk) {
        ForkJoinPool pool = new ForkJoinPool(parallelism);
        try {
            List<ForkJoinTask<long[]>> tasks = new ArrayList<>();
            for (FileNode dir : dirs) {
                tasks.add(pool.submit(new DirectoryTask(dir, dir.getPath().toString(), walk)));
            }
            tasks.forEach(ForkJoinTask::join);
        } finally {
            pool.shutdownNow();
        }
    }

    long minFileSize() {
        return minFileSize;
    }

    /** Files of one folder; those below the threshold are only summed up. */
    static final class DirectFiles {
        private record Big(String name, long size, long modified) {
        }

        private final long minSize;
        private final List<Big> big = new ArrayList<>();
        private long size;
        private long count;
        private long smallSize;
        private long smallCount;
        private long smallModified;

        DirectFiles(long minSize) {
            this.minSize = minSize;
        }

        void add(String name, long fileSize, long modified) {
            size += fileSize;
            count++;
            if (fileSize >= minSize) {
                big.add(new Big(name, fileSize, modified));
            } else {
                smallSize += fileSize;
                smallCount++;
                smallModified = Math.max(smallModified, modified);
            }
        }

        void addTo(FileNode node) {
            big.forEach(f -> node.addFile(f.name(), f.size(), f.modified()));
            if (smallCount > 0) {
                node.addAggregate(smallSize, smallCount, smallModified);
            }
        }

        long size() {
            return size;
        }

        long count() {
            return count;
        }
    }

    private static final class Walk {
        final BooleanSupplier cancelled;
        final ProgressListener listener;
        final LongAdder files = new LongAdder();
        final LongAdder dirs = new LongAdder();
        final LongAdder bytes = new LongAdder();
        final LongAdder skipped = new LongAdder();
        final AtomicLong lastReport = new AtomicLong(System.nanoTime());

        Walk(BooleanSupplier cancelled, ProgressListener listener) {
            this.cancelled = cancelled;
            this.listener = listener;
        }

        void report(String current) {
            if (listener == null) {
                return;
            }
            long now = System.nanoTime();
            long last = lastReport.get();
            // Only the thread that wins the update reports, so the listener is not flooded.
            if (now - last >= PROGRESS_INTERVAL_NANOS && lastReport.compareAndSet(last, now)) {
                listener.onProgress(files.sum(), bytes.sum(), Path.of(current));
            }
        }
    }

    private final class DirectoryTask extends RecursiveTask<long[]> {
        private final FileNode node;
        private final String dir;
        private final Walk walk;

        DirectoryTask(FileNode node, String dir, Walk walk) {
            this.node = node;
            this.dir = dir;
            this.walk = walk;
        }

        @Override
        protected long[] compute() {
            if (walk.cancelled.getAsBoolean()) {
                return new long[2];
            }
            Listing listing = list();

            List<DirectoryTask> subtasks = new ArrayList<>(listing.subdirs.size());
            for (int i = 0; i < listing.subdirs.size(); i++) {
                subtasks.add(new DirectoryTask(listing.subdirNodes.get(i), listing.subdirs.get(i), walk));
            }
            invokeAll(subtasks);

            long size = listing.files.size();
            long files = listing.files.count();
            for (DirectoryTask task : subtasks) {
                long[] sub = task.join();
                size += sub[0];
                files += sub[1];
            }
            listing.files.addTo(node);
            node.setTotals(size, files);
            node.trim();
            walk.report(dir);
            return new long[] {size, files};
        }

        private Listing list() {
            Listing listing = new Listing(minFileSize);
            String prefix = dir.endsWith("\\") ? dir : dir + "\\";
            try {
                DirectoryReader.list(dir, (name, directory, size, modified) -> {
                    if (directory) {
                        listing.subdirs.add(prefix + name);
                        listing.subdirNodes.add(node.addDirectory(name, modified));
                    } else {
                        listing.files.add(name, size, modified);
                    }
                });
            } catch (IOException e) {
                skip(dir, e);
            }
            walk.dirs.add(listing.subdirs.size());
            walk.files.add(listing.files.count());
            walk.bytes.add(listing.files.size());
            return listing;
        }

        private void skip(String file, IOException exc) {
            walk.skipped.increment();
            if (exc instanceof AccessDeniedException) {
                log.warn("No access: {}", file);
            } else {
                log.warn("Cannot read {}: {}", file, exc.toString());
            }
        }
    }

    private static final class Listing {
        final List<String> subdirs = new ArrayList<>();
        final List<FileNode> subdirNodes = new ArrayList<>();
        final DirectFiles files;

        Listing(long minSize) {
            files = new DirectFiles(minSize);
        }
    }
}
