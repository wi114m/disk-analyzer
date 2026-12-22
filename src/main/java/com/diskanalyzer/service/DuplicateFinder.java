package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.util.WinUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/** Compares by size, then by hash of the first and last 64 KB, then by hash of the whole file. */
public class DuplicateFinder {

    private static final Logger log = LoggerFactory.getLogger(DuplicateFinder.class);
    private static final int SAMPLE = 64 * 1024;
    private static final int BUFFER = 1024 * 1024;
    private static final int THREADS = 4;

    public record Group(long size, List<FileNode> files) {
        public long wasted() {
            return size * (files.size() - 1);
        }
    }

    public interface ProgressListener {
        void progress(String phase, long done, long total);
    }

    public List<Group> find(FileNode root, long minSize, BooleanSupplier cancelled, ProgressListener listener) {
        ProgressListener progress = listener != null ? listener : (phase, done, total) -> { };

        Map<Long, List<FileNode>> bySize = new LinkedHashMap<>();
        Deque<FileNode> stack = new ArrayDeque<>(List.of(root));
        while (!stack.isEmpty()) {
            FileNode node = stack.pop();
            if (node.isDirectory()) {
                node.getChildren().forEach(stack::push);
            } else if (!node.isAggregate() && node.getSize() >= minSize) {
                bySize.computeIfAbsent(node.getSize(), k -> new ArrayList<>()).add(node);
            }
        }
        List<List<FileNode>> candidates = bySize.values().stream()
                .filter(l -> l.size() > 1)
                .map(DuplicateFinder::withoutHardLinks)
                .filter(l -> l.size() > 1)
                .toList();

        long sampleTotal = candidates.stream().mapToLong(List::size).sum();
        AtomicLong done = new AtomicLong();
        List<List<FileNode>> sampled = regroup(candidates, file -> {
            checkCancelled(cancelled);
            String hash = sampleHash(file);
            progress.progress("Порівняння початку файлів", done.incrementAndGet(), sampleTotal);
            return hash;
        });

        long fullTotal = sampled.stream().mapToLong(l -> l.size() * l.getFirst().getSize()).sum();
        done.set(0);
        // The samples already cover all of a small file.
        List<List<FileNode>> same = regroup(sampled, file -> file.getSize() <= 2L * SAMPLE ? ""
                : fullHash(file, cancelled, read -> progress.progress(
                        "Перевірка вмісту", done.addAndGet(read), fullTotal)));
        List<Group> groups = new ArrayList<>();
        same.forEach(files -> groups.add(new Group(files.getFirst().getSize(), List.copyOf(files))));
        groups.sort(Comparator.comparingLong(Group::wasted).reversed());
        log.info("Found {} duplicate groups among {} candidates", groups.size(), sampleTotal);
        return groups;
    }

    // Hard links are one file under several names: deleting one frees nothing.
    private static List<FileNode> withoutHardLinks(List<FileNode> files) {
        Map<String, FileNode> byId = new LinkedHashMap<>();
        List<FileNode> unknown = new ArrayList<>();
        for (FileNode file : files) {
            WinUtil.fileId(file.getPath()).ifPresentOrElse(id -> byId.putIfAbsent(id, file), () -> unknown.add(file));
        }
        List<FileNode> result = new ArrayList<>(byId.values());
        result.addAll(unknown);
        return result;
    }

    private interface Hasher {
        String hash(FileNode file) throws IOException;
    }

    private static List<List<FileNode>> regroup(List<List<FileNode>> groups, Hasher hasher) {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            List<List<Future<String>>> hashes = new ArrayList<>();
            for (List<FileNode> group : groups) {
                hashes.add(group.stream().map(file -> pool.submit(() -> hashOrNull(file, hasher))).toList());
            }
            List<List<FileNode>> result = new ArrayList<>();
            for (int i = 0; i < groups.size(); i++) {
                Map<String, List<FileNode>> byHash = new LinkedHashMap<>();
                for (int k = 0; k < groups.get(i).size(); k++) {
                    String hash = hashes.get(i).get(k).get();
                    if (hash != null) {
                        byHash.computeIfAbsent(hash, h -> new ArrayList<>()).add(groups.get(i).get(k));
                    }
                }
                byHash.values().stream().filter(l -> l.size() > 1).forEach(result::add);
            }
            return result;
        } catch (ExecutionException e) {
            if (e.getCause() instanceof CancellationException cancelled) {
                throw cancelled;
            }
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } finally {
            pool.shutdownNow();
        }
    }

    private static String hashOrNull(FileNode file, Hasher hasher) {
        try {
            return hasher.hash(file);
        } catch (IOException e) {
            // Locked, deleted or changed since the scan.
            log.debug("Skipping {}: {}", file.getPath(), e.toString());
            return null;
        }
    }

    static String sampleHash(FileNode file) throws IOException {
        MessageDigest digest = sha256();
        try (FileChannel channel = open(file)) {
            ByteBuffer buffer = ByteBuffer.allocate(SAMPLE);
            readAt(channel, 0, buffer, digest);
            long tail = file.getSize() - SAMPLE;
            if (tail > SAMPLE) {
                readAt(channel, tail, buffer, digest);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    static String fullHash(FileNode file, BooleanSupplier cancelled, LongConsumer onRead)
            throws IOException {
        MessageDigest digest = sha256();
        try (FileChannel channel = open(file)) {
            ByteBuffer buffer = ByteBuffer.allocate(BUFFER);
            int n;
            while ((n = channel.read(buffer)) > 0) {
                checkCancelled(cancelled);
                buffer.flip();
                digest.update(buffer);
                buffer.clear();
                onRead.accept(n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static FileChannel open(FileNode file) throws IOException {
        Path path = file.getPath();
        FileChannel channel = FileChannel.open(path, StandardOpenOption.READ);
        if (channel.size() != file.getSize()) {
            channel.close();
            throw new IOException("Size changed since the scan");
        }
        return channel;
    }

    private static void readAt(FileChannel channel, long position, ByteBuffer buffer, MessageDigest digest)
            throws IOException {
        buffer.clear();
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, position + buffer.position()) <= 0) {
                break;
            }
        }
        buffer.flip();
        digest.update(buffer);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException();
        }
    }
}
