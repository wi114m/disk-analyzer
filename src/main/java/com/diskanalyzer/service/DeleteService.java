package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.util.Format;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.DosFileAttributeView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public class DeleteService {

    private static final Logger log = LoggerFactory.getLogger(DeleteService.class);

    public enum Outcome { DELETED, PARTIAL, FAILED }

    public record Plan(List<FileNode> targets, Map<FileNode, String> skipped) {
        public long totalSize() {
            return targets.stream().mapToLong(FileNode::getSize).sum();
        }
    }

    /** {@code rescanned} is the new tree of a directory that was deleted only partly. */
    public record Result(FileNode node, Outcome outcome, FileNode rescanned, String error) {
    }

    private final ProtectedPaths protectedPaths;
    private final Scanner scanner;

    public DeleteService(ProtectedPaths protectedPaths, Scanner scanner) {
        this.protectedPaths = protectedPaths;
        this.scanner = scanner;
    }

    public Plan plan(List<FileNode> selected, boolean toTrash) {
        List<FileNode> targets = new ArrayList<>();
        Map<FileNode, String> skipped = new LinkedHashMap<>();
        for (FileNode node : new LinkedHashSet<>(selected)) {
            if (node.isAggregate()) {
                skipped.put(node, "дрібні файли видаляються разом із папкою");
            } else if (node.isRoot()) {
                skipped.put(node, "корінь сканування");
            } else {
                Optional<String> reason = protectedPaths.check(node.getPath());
                if (reason.isPresent()) {
                    skipped.put(node, reason.get());
                } else {
                    targets.add(node);
                }
            }
        }
        Set<FileNode> targetSet = new HashSet<>(targets);
        targets.removeIf(n -> hasAncestorIn(n, targetSet));
        skipped.keySet().removeIf(n -> hasAncestorIn(n, targetSet));
        if (toTrash) {
            skipTooBigForTrash(targets, skipped);
        }
        return new Plan(targets, skipped);
    }

    private static void skipTooBigForTrash(List<FileNode> targets, Map<FileNode, String> skipped) {
        Map<Path, Long> free = new HashMap<>();
        targets.removeIf(node -> {
            Path path = node.getPath();
            long left = free.computeIfAbsent(path.getRoot(), RecycleBin::capacity);
            if (node.getSize() <= left) {
                free.put(path.getRoot(), left - node.getSize());
                return false;
            }
            skipped.put(node, tooBig(path));
            return true;
        });
    }

    private static String tooBig(Path path) {
        long capacity = RecycleBin.capacity(path);
        return capacity == 0 ? "на цьому диску немає кошика, можна лише видалити назавжди"
                : "не вміститься в кошик (до " + Format.size(capacity) + "), можна лише видалити назавжди";
    }

    public Result moveToTrash(FileNode node) {
        Path path = node.getPath();
        String error = null;
        try {
            // The folder may have grown since the scan.
            if (CleanupService.sizeOf(path) > RecycleBin.capacity(path)) {
                return new Result(node, Outcome.FAILED, null, tooBig(path));
            }
            RecycleBin.move(path);
        } catch (IOException | RuntimeException e) {
            error = e.getMessage();
        }
        return outcome(node, path, error);
    }

    public Result deletePermanently(FileNode node) {
        Path path = node.getPath();
        String error = null;
        try {
            deleteTree(path);
        } catch (IOException e) {
            error = e instanceof AccessDeniedException ? "немає доступу: " + e.getMessage() : e.toString();
        }
        return outcome(node, path, error);
    }

    private Result outcome(FileNode node, Path path, String error) {
        if (error != null) {
            log.warn("Cannot delete {}: {}", path, error);
        }
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            log.info("Deleted {}", path);
            return new Result(node, Outcome.DELETED, null, null);
        }
        if (node.isDirectory()) {
            try {
                FileNode fresh = scanner.scan(path, () -> false, null).root();
                return new Result(node, Outcome.PARTIAL, fresh, error);
            } catch (IOException e) {
                log.warn("Cannot rescan {} after delete: {}", path, e.toString());
            }
        }
        return new Result(node, Outcome.FAILED, null, error != null ? error : "файл не видалено");
    }

    /** Removes links without following them. Goes on after errors and throws the first one at the end. */
    static void deleteTree(Path root) throws IOException {
        // A link given as the root goes as a link too, never what it points to.
        BasicFileAttributes rootAttrs = Files.readAttributes(root, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (Links.isLink(root, rootAttrs)) {
            Files.delete(root);
            return;
        }
        List<IOException> errors = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (!dir.equals(root) && Links.isLink(dir, attrs)) {
                    tryDelete(dir, errors);
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                tryDelete(file, errors);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                errors.add(exc);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                if (exc != null) {
                    errors.add(exc);
                }
                tryDelete(dir, errors);
                return FileVisitResult.CONTINUE;
            }
        });
        if (!errors.isEmpty()) {
            errors.forEach(e -> log.debug("Delete error: {}", e.toString()));
            throw errors.getFirst();
        }
    }

    private static void tryDelete(Path path, List<IOException> errors) {
        try {
            Files.delete(path);
        } catch (AccessDeniedException e) {
            // Windows refuses to delete read-only files; clear the flag and try once more.
            DosFileAttributeView dos = Files.getFileAttributeView(path, DosFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS);
            try {
                if (dos != null && dos.readAttributes().isReadOnly()) {
                    dos.setReadOnly(false);
                    Files.delete(path);
                    return;
                }
            } catch (IOException retry) {
                errors.add(retry);
                return;
            }
            errors.add(e);
        } catch (IOException e) {
            errors.add(e);
        }
    }

    private static boolean hasAncestorIn(FileNode node, Set<FileNode> set) {
        for (FileNode p = node.getParent(); p != null; p = p.getParent()) {
            if (set.contains(p)) {
                return true;
            }
        }
        return false;
    }
}
