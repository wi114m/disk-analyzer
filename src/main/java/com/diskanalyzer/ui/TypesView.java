package com.diskanalyzer.ui;

import com.diskanalyzer.service.FileStats;
import com.diskanalyzer.util.Format;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;

import java.util.List;
import java.util.function.Function;

class TypesView extends SplitPane {

    private final TableView<FileStats.Group> groups = new TableView<>();
    private final TableView<FileStats.Extension> extensions = new TableView<>();
    private long total;

    TypesView() {
        groups.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        groups.setPlaceholder(AppIcon.emptyState("Немає даних", "Проскануйте диск або папку"));
        TableColumn<FileStats.Group, String> type = new TableColumn<>("Тип");
        type.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue().category().title()));
        type.setPrefWidth(200);
        groups.getColumns().setAll(List.of(type,
                sizeColumn("Розмір", FileStats.Group::size),
                percentColumn(FileStats.Group::size),
                countColumn(FileStats.Group::count)));

        extensions.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        extensions.setPlaceholder(new Label("Виберіть тип зліва"));
        TableColumn<FileStats.Extension, String> ext = new TableColumn<>("Розширення");
        ext.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(
                c.getValue().name().isEmpty() ? "без розширення" : "." + c.getValue().name()));
        ext.setPrefWidth(160);
        extensions.getColumns().setAll(List.of(ext,
                sizeColumn("Розмір", FileStats.Extension::size),
                countColumn(FileStats.Extension::count)));

        groups.getSelectionModel().selectedItemProperty().addListener((obs, old, group) ->
                extensions.getItems().setAll(group == null ? List.of() : group.extensions()));

        getItems().setAll(groups, extensions);
        setDividerPositions(0.55);
    }

    void show(List<FileStats.Group> data) {
        total = data.stream().mapToLong(FileStats.Group::size).sum();
        groups.getItems().setAll(data);
        groups.getSelectionModel().clearSelection();
        extensions.getItems().clear();
        if (!data.isEmpty()) {
            groups.getSelectionModel().selectFirst();
        }
    }

    private static <T> TableColumn<T, Long> sizeColumn(String title, Function<T, Long> value) {
        TableColumn<T, Long> col = longColumn(title, value, Format::size);
        col.setSortType(TableColumn.SortType.DESCENDING);
        return col;
    }

    private static <T> TableColumn<T, Long> countColumn(Function<T, Long> value) {
        return longColumn("Файлів", value, Format::count);
    }

    private <T> TableColumn<T, Long> percentColumn(Function<T, Long> value) {
        return longColumn("%", value, v -> total == 0 ? "" : Format.percent((double) v / total));
    }

    private static <T> TableColumn<T, Long> longColumn(String title, Function<T, Long> value,
                                                       Function<Long, String> format) {
        TableColumn<T, Long> col = new TableColumn<>(title);
        col.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(value.apply(c.getValue())));
        col.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Long item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : format.apply(item));
            }
        });
        col.setStyle("-fx-alignment: CENTER-RIGHT;");
        col.setPrefWidth(110);
        return col;
    }
}
