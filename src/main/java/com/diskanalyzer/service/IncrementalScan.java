package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.JournalMark;
import com.diskanalyzer.model.ScanResult;
import com.diskanalyzer.service.ChangeJournal.Changes;
import com.diskanalyzer.service.ChangeJournal.Folder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Brings an earlier scan up to date by listing only the folders named in the change journal. */
final class IncrementalScan {

    private static final Logger log = LoggerFactory.getLogger(IncrementalScan.class);
    private static final int MAX_CHANGED = 60_000;

    private final Scanner scanner;
    private final Map<FileNode, Map<String, FileNode>> folders = new IdentityHashMap<>();

    IncrementalScan(Scanner scanner) {
        this.scanner = scanner;
    }

    /** Changes the given tree. Empty if a full scan is needed. */
    Optional<ScanResult> update(ScanResult old, BooleanSupplier cancelled) throws IOException {
        Instant start = Instant.now();
        FileNode root = old.root();
        Path rootPath = root.getPath();
        Optional<ChangeJournal> opened = old.mark() == null ? Optional.empty() : ChangeJournal.open(rootPath);
        if (opened.isEmpty()) {
            return Optional.empty();
        }
        // The journal gives real paths, which would not match short names or substituted drives.
        if (!rootPath.toRealPath().equals(rootPath)) {
            opened.get().close();
            return Optional.empty();
        }
        try (ChangeJournal journal = opened.get()) {
            JournalMark mark = journal.mark();
            Optional<Changes> changes = journal.since(old.mark());
            if (changes.isEmpty() || changes.get().changed().size() > MAX_CHANGED) {
                log.info("The change journal cannot be used for {}, scanning in full", rootPath);
                return Optional.empty();
            }
            Set<Path> replaced = new HashSet<>();
            resolve(journal, changes.get().replaced(), rootPath).forEach(f -> replaced.add(f.path()));
            if (replaced.contains(rootPath)) {
                return Optional.empty();
            }
            List<Folder> changed = resolve(journal, changes.get().changed(), rootPath);
            changed.sort(Comparator.comparingInt(f -> f.path().getNameCount()));

            List<FileNode> added = new ArrayList<>();
            Set<FileNode> addedSet = new HashSet<>();
            for (Folder folder : changed) {
                if (cancelled.getAsBoolean()) {
                    break;
                }
                FileNode node = find(root, rootPath, folder.path());
                if (node == null || addedSet.contains(node)) {
                    continue;
                }
                List<FileNode> fresh = relist(node, folder, replaced);
                added.addAll(fresh);
                addedSet.addAll(fresh);
            }
            scanner.fill(added, cancelled);
            for (FileNode node : added) {
                node.getParent().addTotals(node.getSize(), node.getFileCount());
            }

            Duration time = Duration.between(start, Instant.now());
            log.info("Updated {} in {} ms: {} changed folders, {} new", rootPath, time.toMillis(),
                    changed.size(), added.size());
            return Optional.of(new ScanResult(root, root.getFileCount(), countFolders(root), old.skipped(),
                    start, time, cancelled.getAsBoolean(), mark));
        }
    }

    private static List<Folder> resolve(ChangeJournal journal, Collection<Long> ids, Path root) {
        return new ArrayList<>(ids.parallelStream()
                .map(journal::resolve)
                .flatMap(Optional::stream)
                .filter(f -> f.path().startsWith(root))
                .toList());
    }

    /** Returns the folders that still have to be scanned. */
    private List<FileNode> relist(FileNode node, Folder folder, Set<Path> replaced) {
        List<String> names = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        Scanner.DirectFiles files = new Scanner.DirectFiles(scanner.minFileSize());
        try {
            DirectoryReader.list(folder.path().toString(), (name, directory, size, modified) -> {
                if (directory) {
                    names.add(name);
                    times.add(modified);
                } else {
                    files.add(name, size, modified);
                }
            });
        } catch (IOException e) {
            log.debug("Cannot list {}: {}", folder.path(), e.toString());
            return List.of();
        }

        Map<String, FileNode> known = foldersOf(node);
        long size = node.getSize();
        long count = node.getFileCount();
        node.clearChildren();
        node.setLastModified(folder.modified());
        List<FileNode> added = new ArrayList<>();
        Map<String, FileNode> current = new HashMap<>();
        long newSize = files.size();
        long newCount = files.count();
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            FileNode child = known.get(name);
            if (child == null || replaced.contains(folder.path().resolve(name))) {
                child = node.addDirectory(name, times.get(i));
                added.add(child);
            } else {
                node.addKnown(child);
                child.setLastModified(times.get(i));
                newSize += child.getSize();
                newCount += child.getFileCount();
            }
            current.put(name, child);
        }
        files.addTo(node);
        node.trim();
        node.addTotals(newSize - size, newCount - count);
        folders.put(node, current);
        return added;
    }

    private FileNode find(FileNode root, Path rootPath, Path path) {
        FileNode node = root;
        if (path.equals(rootPath)) {
            return node;
        }
        for (Path part : rootPath.relativize(path)) {
            node = foldersOf(node).get(part.toString());
            if (node == null) {
                return null;
            }
        }
        return node;
    }

    private Map<String, FileNode> foldersOf(FileNode node) {
        return folders.computeIfAbsent(node, n -> {
            Map<String, FileNode> byName = new HashMap<>();
            for (FileNode child : n.getChildren()) {
                if (child.isDirectory()) {
                    byName.put(child.getName(), child);
                }
            }
            return byName;
        });
    }

    private static long countFolders(FileNode root) {
        long count = 0;
        Deque<FileNode> stack = new ArrayDeque<>(List.of(root));
        while (!stack.isEmpty()) {
            for (FileNode child : stack.pop().getChildren()) {
                if (child.isDirectory()) {
                    count++;
                    stack.push(child);
                }
            }
        }
        return count;
    }
}
