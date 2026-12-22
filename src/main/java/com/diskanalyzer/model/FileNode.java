package com.diskanalyzer.model;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Only the root keeps a full path, other nodes build it from their parents to save memory.
 * Files below the scanner threshold are summed up in one "aggregate" child per directory.
 */
public final class FileNode {

    private FileNode parent;
    private String name;
    private final boolean directory;
    private final boolean aggregate;
    private long size;
    private long fileCount;
    private long lastModified;
    private ArrayList<FileNode> children;

    private FileNode(FileNode parent, String name, boolean directory, boolean aggregate) {
        this.parent = parent;
        this.name = name;
        this.directory = directory;
        this.aggregate = aggregate;
    }

    public static FileNode root(Path path, long lastModified) {
        FileNode node = new FileNode(null, path.toAbsolutePath().toString(), true, false);
        node.lastModified = lastModified;
        return node;
    }

    public FileNode addDirectory(String name, long lastModified) {
        FileNode node = new FileNode(this, name, true, false);
        node.lastModified = lastModified;
        addChild(node);
        return node;
    }

    public FileNode addFile(String name, long size, long lastModified) {
        FileNode node = new FileNode(this, name, false, false);
        node.size = size;
        node.fileCount = 1;
        node.lastModified = lastModified;
        addChild(node);
        return node;
    }

    public FileNode addAggregate(long size, long fileCount, long lastModified) {
        FileNode node = new FileNode(this, null, false, true);
        node.size = size;
        node.fileCount = fileCount;
        node.lastModified = lastModified;
        addChild(node);
        return node;
    }

    private void addChild(FileNode node) {
        if (!directory) {
            throw new IllegalStateException("Not a directory: " + name);
        }
        if (children == null) {
            children = new ArrayList<>(4);
        }
        children.add(node);
    }

    public void clearChildren() {
        children = null;
    }

    /** Puts back a child removed by {@link #clearChildren()}. */
    public void addKnown(FileNode child) {
        addChild(child);
    }

    public void detach() {
        if (parent == null) {
            throw new IllegalStateException("Cannot detach a root node");
        }
        parent.children.remove(this);
        parent.addTotals(-size, -fileCount);
        parent = null;
    }

    public void attach(FileNode subtree) {
        if (subtree.parent != null) {
            throw new IllegalArgumentException("Not a root node: " + subtree);
        }
        Path fileName = Path.of(subtree.name).getFileName();
        subtree.name = fileName != null ? fileName.toString() : subtree.name;
        subtree.parent = this;
        addChild(subtree);
        addTotals(subtree.size, subtree.fileCount);
    }

    public FileNode find(Path path) {
        Path base = getPath();
        Path target = path.toAbsolutePath().normalize();
        // Windows paths compare case-insensitively here.
        if (!target.startsWith(base)) {
            return null;
        }
        FileNode node = this;
        for (Path part : base.relativize(target)) {
            String name = part.toString();
            if (name.isEmpty()) {
                continue;
            }
            node = node.getChildren().stream()
                    .filter(c -> !c.aggregate && c.name.equalsIgnoreCase(name))
                    .findFirst()
                    .orElse(null);
            if (node == null) {
                return null;
            }
        }
        return node;
    }

    public boolean isRoot() {
        return parent == null;
    }

    public void trim() {
        if (children != null) {
            children.trimToSize();
        }
    }

    public void addTotals(long size, long files) {
        for (FileNode n = this; n != null; n = n.parent) {
            n.size += size;
            n.fileCount += files;
        }
    }

    /** Does not touch the ancestors: the scanner sums up every subtree itself. */
    public void setTotals(long size, long files) {
        this.size = size;
        this.fileCount = files;
    }

    public Path getPath() {
        if (parent == null) {
            return Path.of(name);
        }
        return aggregate ? parent.getPath() : parent.getPath().resolve(name);
    }

    public FileNode getParent() {
        return parent;
    }

    public String getName() {
        return name;
    }

    public boolean isDirectory() {
        return directory;
    }

    public boolean isAggregate() {
        return aggregate;
    }

    public long getSize() {
        return size;
    }

    public long getFileCount() {
        return fileCount;
    }

    public long getLastModified() {
        return lastModified;
    }

    public void setLastModified(long lastModified) {
        this.lastModified = lastModified;
    }

    public List<FileNode> getChildren() {
        return children == null ? List.of() : Collections.unmodifiableList(children);
    }

    public boolean hasChildren() {
        return children != null && !children.isEmpty();
    }

    @Override
    public String toString() {
        return aggregate ? "<" + fileCount + " small files>" : name;
    }
}
