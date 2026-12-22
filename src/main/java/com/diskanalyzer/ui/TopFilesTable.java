package com.diskanalyzer.ui;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.FolderHint;
import com.diskanalyzer.service.FolderHints;
import com.diskanalyzer.util.Format;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.control.Label;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

class TopFilesTable extends TableView<FileNode> {

    TopFilesTable(FolderHints hints) {
        getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        setPlaceholder(AppIcon.emptyState("Немає даних", "Тут з'являться найбільші файли після сканування"));

        TableColumn<FileNode, String> name = textColumn("Ім'я", FileNode::getName);
        name.setPrefWidth(250);

        TableColumn<FileNode, Long> size = new TableColumn<>("Розмір");
        size.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue().getSize()));
        size.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Long item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : Format.size(item));
            }
        });
        size.setStyle("-fx-alignment: CENTER-RIGHT;");
        size.setPrefWidth(110);
        size.setSortType(TableColumn.SortType.DESCENDING);

        TableColumn<FileNode, String> folder = textColumn("Папка",
                n -> n.getParent() == null ? "" : n.getParent().getPath().toString());
        folder.setPrefWidth(330);
        folder.setStyle("-fx-text-overrun: leading-ellipsis;");

        TableColumn<FileNode, String> hint = textColumn("Що це",
                n -> hints.explain(n).map(FolderHint::title).orElse(""));
        hint.setPrefWidth(180);

        TableColumn<FileNode, String> modified = textColumn("Змінено", n -> Format.date(n.getLastModified()));
        modified.setPrefWidth(140);

        getColumns().setAll(List.of(name, hint, size, folder, modified));
        getSortOrder().setAll(List.of(size));
    }

    void show(List<FileNode> files) {
        getItems().setAll(files);
        sort();
    }

    List<FileNode> selectedNodes() {
        return getSelectionModel().getSelectedItems().stream().filter(Objects::nonNull).toList();
    }

    private static TableColumn<FileNode, String> textColumn(String title, Function<FileNode, String> value) {
        TableColumn<FileNode, String> col = new TableColumn<>(title);
        col.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(value.apply(c.getValue())));
        return col;
    }
}
