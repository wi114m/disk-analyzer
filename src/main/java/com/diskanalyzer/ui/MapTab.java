package com.diskanalyzer.ui;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.service.FolderHints;
import com.diskanalyzer.util.Format;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.OverrunStyle;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

class MapTab extends BorderPane {

    private final TreemapView map = new TreemapView();
    private final Label path = new Label();
    private final Label hoverInfo = new Label(" ");
    private final HintBar hintBar;

    MapTab(FolderHints hints) {
        hintBar = new HintBar(hints);
        Button up = new Button("Вгору");
        up.setOnAction(e -> map.up());
        up.setDisable(true);
        Button root = new Button("До кореня");
        root.disableProperty().bind(up.disableProperty());
        root.setOnAction(e -> map.goToRoot());
        up.setMinWidth(USE_PREF_SIZE);
        root.setMinWidth(USE_PREF_SIZE);
        path.getStyleClass().add("map-path");
        path.setTextOverrun(OverrunStyle.CENTER_ELLIPSIS);

        HBox bar = new HBox(8, up, root, path);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(6, 0, 6, 0));

        hoverInfo.getStyleClass().add("map-hover");
        hoverInfo.setPadding(new Insets(4, 0, 4, 0));

        setTop(bar);
        setCenter(map);
        setBottom(new VBox(hoverInfo, hintBar));

        map.currentProperty().addListener((obs, old, node) -> {
            path.setText(title(node));
            up.setDisable(node == null || node.getParent() == null);
            hintBar.show(node);
        });
        map.hoveredProperty().addListener((obs, old, node) -> {
            hoverInfo.setText(describe(node));
            hintBar.show(node != null ? node : map.currentProperty().get());
        });
    }

    TreemapView map() {
        return map;
    }

    void show(FileNode root) {
        map.setScanRoot(root);
    }

    void refresh() {
        map.refresh();
        FileNode node = map.currentProperty().get();
        path.setText(title(node));
    }

    private static String title(FileNode node) {
        return node == null ? "" : node.getPath() + ", " + Format.size(node.getSize());
    }

    private static String describe(FileNode node) {
        if (node == null) {
            return " ";
        }
        String text = (node.isAggregate() ? node.getPath() + "\\" + FileTable.displayName(node) : node.getPath().toString())
                + ", " + Format.size(node.getSize());
        if (node.isDirectory() || node.isAggregate()) {
            text += ", " + Format.files(node.getFileCount());
        }
        return text;
    }
}
