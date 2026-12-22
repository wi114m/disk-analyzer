package com.diskanalyzer.ui;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.FolderHint;
import com.diskanalyzer.service.DeleteService;
import com.diskanalyzer.service.FolderHints;
import com.diskanalyzer.util.Format;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeTableCell;
import javafx.scene.control.TreeTableColumn;
import javafx.scene.control.TreeTableRow;
import javafx.scene.control.TreeTableView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

class FileTable extends TreeTableView<FileNode> {

    private final TreeTableColumn<FileNode, Long> sizeColumn;

    FileTable(FolderHints hints) {
        setShowRoot(true);
        setColumnResizePolicy(TreeTableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        setPlaceholder(AppIcon.emptyState("Ще нічого не проскановано",
                "Виберіть диск зліва і натисніть «Сканувати диск» або відкрийте окрему папку"));

        TreeTableColumn<FileNode, FileNode> name = new TreeTableColumn<>("Ім'я");
        name.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue().getValue()));
        name.setComparator(Comparator.comparing(n -> displayName(n).toLowerCase()));
        name.setCellFactory(c -> new NameCell());
        name.setPrefWidth(300);

        sizeColumn = column("Розмір", FileNode::getSize, Format::size);
        sizeColumn.setPrefWidth(110);
        sizeColumn.setSortType(TreeTableColumn.SortType.DESCENDING);

        TreeTableColumn<FileNode, Double> percent = new TreeTableColumn<>("% від папки");
        percent.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(ratio(c.getValue().getValue())));
        percent.setCellFactory(c -> new PercentCell());
        percent.setPrefWidth(150);

        TreeTableColumn<FileNode, String> hint = new TreeTableColumn<>("Що це");
        hint.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(
                hints.find(c.getValue().getValue()).map(FolderHint::title).orElse("")));
        hint.setPrefWidth(190);

        TreeTableColumn<FileNode, Long> files = column("Файлів", FileNode::getFileCount, Format::count);
        files.setPrefWidth(100);

        TreeTableColumn<FileNode, Long> modified = column("Змінено", FileNode::getLastModified, Format::date);
        modified.setPrefWidth(140);

        getColumns().setAll(List.of(name, hint, sizeColumn, percent, files, modified));

        // Right click should act on the row under the cursor, like in Explorer.
        setRowFactory(t -> {
            TreeTableRow<FileNode> row = new TreeTableRow<>();
            row.addEventFilter(MouseEvent.MOUSE_PRESSED, e -> {
                if (e.getButton() == MouseButton.SECONDARY && !row.isEmpty() && !row.isSelected()) {
                    getSelectionModel().clearAndSelect(row.getIndex());
                }
            });
            return row;
        });
    }

    void show(FileNode root) {
        if (root == null) {
            setRoot(null);
            return;
        }
        FileTreeItem item = new FileTreeItem(root);
        item.setExpanded(true);
        // Children of a freshly opened folder come in size order; re-apply the
        // user's sort so they match the rest of the table. The event bubbles up to the root.
        item.addEventHandler(TreeItem.<FileNode>branchExpandedEvent(), e -> Platform.runLater(this::sort));
        setRoot(item);
        getSortOrder().setAll(List.of(sizeColumn));
        sizeColumn.setSortType(TreeTableColumn.SortType.DESCENDING);
        sort();
    }

    List<FileNode> selectedNodes() {
        return getSelectionModel().getSelectedItems().stream()
                .filter(Objects::nonNull)
                .map(TreeItem::getValue)
                .toList();
    }

    void reveal(FileNode node) {
        Deque<FileNode> chain = new ArrayDeque<>();
        for (FileNode n = node; n != null; n = n.getParent()) {
            chain.push(n);
        }
        TreeItem<FileNode> item = getRoot();
        if (item == null || item.getValue() != chain.pop()) {
            return;
        }
        while (!chain.isEmpty()) {
            item.setExpanded(true);
            FileNode next = chain.pop();
            item = item.getChildren().stream().filter(c -> c.getValue() == next).findFirst().orElse(null);
            if (item == null) {
                return;
            }
        }
        TreeItem<FileNode> target = item;
        // Opening a folder schedules a sort, so the row is final only after that.
        Platform.runLater(() -> {
            getSelectionModel().clearSelection();
            getSelectionModel().select(target);
            scrollTo(Math.max(0, getRow(target) - 5));
            requestFocus();
        });
    }

    TreeItem<FileNode> findItem(FileNode node) {
        Deque<FileNode> chain = new ArrayDeque<>();
        for (FileNode n = node; n != null; n = n.getParent()) {
            chain.push(n);
        }
        TreeItem<FileNode> item = getRoot();
        if (item == null || item.getValue() != chain.pop()) {
            return null;
        }
        while (!chain.isEmpty()) {
            FileNode next = chain.pop();
            if (!(item instanceof FileTreeItem loadedItem) || !loadedItem.isLoaded()) {
                return null;
            }
            item = item.getChildren().stream().filter(c -> c.getValue() == next).findFirst().orElse(null);
            if (item == null) {
                return null;
            }
        }
        return item;
    }

    /** Items have to be looked up before the delete, while the nodes still have their parents. */
    void applyDeletion(Map<FileNode, TreeItem<FileNode>> items, List<DeleteService.Result> results) {
        getSelectionModel().clearSelection();
        for (DeleteService.Result r : results) {
            TreeItem<FileNode> item = items.get(r.node());
            TreeItem<FileNode> parent = item != null ? item.getParent() : null;
            if (parent == null) {
                continue;
            }
            switch (r.outcome()) {
                case DELETED -> parent.getChildren().remove(item);
                case PARTIAL -> parent.getChildren().set(parent.getChildren().indexOf(item),
                        new FileTreeItem(r.rescanned()));
                case FAILED -> {
                }
            }
        }
        refresh();
        sort();
    }

    private static TreeTableColumn<FileNode, Long> column(String title, Function<FileNode, Long> value,
                                                          Function<Long, String> format) {
        TreeTableColumn<FileNode, Long> col = new TreeTableColumn<>(title);
        col.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(value.apply(c.getValue().getValue())));
        col.setCellFactory(c -> new TreeTableCell<>() {
            @Override
            protected void updateItem(Long item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : format.apply(item));
            }
        });
        col.setStyle("-fx-alignment: CENTER-RIGHT;");
        return col;
    }

    private static double ratio(FileNode node) {
        FileNode parent = node.getParent();
        if (parent == null) {
            return 1.0;
        }
        return parent.getSize() == 0 ? 0 : (double) node.getSize() / parent.getSize();
    }

    static String displayName(FileNode node) {
        if (node.isAggregate()) {
            return "Дрібні файли (" + Format.count(node.getFileCount()) + ")";
        }
        return node.getName();
    }

    private static class NameCell extends TreeTableCell<FileNode, FileNode> {
        @Override
        protected void updateItem(FileNode item, boolean empty) {
            super.updateItem(item, empty);
            getStyleClass().removeAll("dir-cell", "aggregate-cell");
            if (empty || item == null) {
                setText(null);
                return;
            }
            setText(displayName(item));
            if (item.isAggregate()) {
                getStyleClass().add("aggregate-cell");
            } else if (item.isDirectory()) {
                getStyleClass().add("dir-cell");
            }
        }
    }

    private static class PercentCell extends TreeTableCell<FileNode, Double> {
        private final ProgressBar bar = new ProgressBar();
        private final Label label = new Label();
        private final HBox box = new HBox(8, bar, label);

        PercentCell() {
            bar.getStyleClass().add("percent-bar");
            bar.setPrefWidth(60);
            label.setMinWidth(50);
            box.setAlignment(Pos.CENTER_LEFT);
        }

        @Override
        protected void updateItem(Double item, boolean empty) {
            super.updateItem(item, empty);
            if (empty || item == null) {
                setGraphic(null);
                return;
            }
            bar.setProgress(item);
            label.setText(Format.percent(item));
            setGraphic(box);
        }
    }
}
