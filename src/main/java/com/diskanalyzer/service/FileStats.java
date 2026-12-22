package com.diskanalyzer.service;

import com.diskanalyzer.model.FileCategory;
import com.diskanalyzer.model.FileNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.function.Consumer;

public final class FileStats {

    public record Extension(String name, long size, long count) {
    }

    public record Group(FileCategory category, long size, long count, List<Extension> extensions) {
    }

    private static final Comparator<FileNode> BY_SIZE = Comparator.comparingLong(FileNode::getSize);

    private FileStats() {
    }

    public static List<FileNode> topFiles(FileNode root, int limit) {
        PriorityQueue<FileNode> heap = new PriorityQueue<>(limit + 1, BY_SIZE);
        walkFiles(root, file -> {
            if (!file.isAggregate()) {
                heap.add(file);
                if (heap.size() > limit) {
                    heap.poll();
                }
            }
        });
        List<FileNode> result = new ArrayList<>(heap);
        result.sort(BY_SIZE.reversed());
        return result;
    }

    public static List<Group> byCategory(FileNode root) {
        Map<FileCategory, Map<String, long[]>> totals = new EnumMap<>(FileCategory.class);
        walkFiles(root, file -> {
            String ext = file.isAggregate() ? "" : FileCategory.extensionOf(file.getName());
            FileCategory category = file.isAggregate() ? FileCategory.SMALL : FileCategory.ofExtension(ext);
            long[] t = totals.computeIfAbsent(category, c -> new HashMap<>())
                    .computeIfAbsent(ext, e -> new long[2]);
            t[0] += file.getSize();
            t[1] += file.getFileCount();
        });
        List<Group> groups = new ArrayList<>();
        totals.forEach((category, byExt) -> {
            List<Extension> extensions = new ArrayList<>();
            long size = 0;
            long count = 0;
            for (Map.Entry<String, long[]> e : byExt.entrySet()) {
                extensions.add(new Extension(e.getKey(), e.getValue()[0], e.getValue()[1]));
                size += e.getValue()[0];
                count += e.getValue()[1];
            }
            extensions.sort(Comparator.comparingLong(Extension::size).reversed());
            groups.add(new Group(category, size, count, extensions));
        });
        groups.sort(Comparator.comparingLong(Group::size).reversed());
        return groups;
    }

    // Iterative on purpose: deep folder trees would overflow the stack otherwise.
    private static void walkFiles(FileNode root, Consumer<FileNode> action) {
        Deque<FileNode> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            FileNode node = stack.pop();
            if (node.isDirectory()) {
                node.getChildren().forEach(stack::push);
            } else {
                action.accept(node);
            }
        }
    }
}
