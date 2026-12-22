package com.diskanalyzer.ui;

import com.diskanalyzer.model.FileNode;
import javafx.collections.ObservableList;
import javafx.scene.control.TreeItem;

import java.util.Comparator;

class FileTreeItem extends TreeItem<FileNode> {

    private static final Comparator<FileNode> BY_SIZE_DESC =
            Comparator.comparingLong(FileNode::getSize).reversed();

    private boolean loaded;

    FileTreeItem(FileNode node) {
        super(node);
    }

    boolean isLoaded() {
        return loaded;
    }

    @Override
    public boolean isLeaf() {
        return !getValue().hasChildren();
    }

    @Override
    public ObservableList<TreeItem<FileNode>> getChildren() {
        if (!loaded) {
            loaded = true;
            super.getChildren().setAll(getValue().getChildren().stream()
                    .sorted(BY_SIZE_DESC)
                    .map(FileTreeItem::new)
                    .toList());
        }
        return super.getChildren();
    }
}
