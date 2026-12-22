package com.diskanalyzer.ui;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.FolderHint;
import com.diskanalyzer.service.DeleteService;
import com.diskanalyzer.service.FolderHints;
import com.diskanalyzer.util.Format;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class Dialogs {

    private static final int MAX_HINTS = 4;

    private Dialogs() {
    }

    static boolean confirmDelete(Window owner, DeleteService.Plan plan, boolean toTrash, FolderHints hints) {
        ButtonType ok = new ButtonType(toTrash ? "Перемістити в кошик" : "Видалити назавжди",
                ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType("Скасувати", ButtonBar.ButtonData.CANCEL_CLOSE);

        Alert alert = new Alert(toTrash ? Alert.AlertType.CONFIRMATION : Alert.AlertType.WARNING, "", ok, cancel);
        alert.initOwner(owner);
        alert.setTitle(toTrash ? "Перемістити в кошик" : "Видалити назавжди");
        int count = plan.targets().size();
        String what = count == 1 ? FileTable.displayName(plan.targets().getFirst()) : count + " шт.";
        alert.setHeaderText((toTrash ? "Перемістити в кошик " : "Видалити назавжди ")
                + what + " (" + Format.size(plan.totalSize()) + ")?");

        VBox content = new VBox(8);
        content.getChildren().add(pathList(plan.targets().stream()
                .map(n -> n.getPath() + "    " + Format.size(n.getSize()))
                .toList()));
        plan.targets().stream()
                .flatMap(n -> hints.warnings(n).stream())
                .distinct()
                .limit(MAX_HINTS)
                .forEach(h -> content.getChildren().add(hintLine(h)));
        if (!plan.skipped().isEmpty()) {
            content.getChildren().addAll(new Label("Не будуть видалені:"), pathList(skippedLines(plan.skipped())));
        }
        if (!toTrash) {
            Label warning = new Label("Відновити ці файли потім не вийде.");
            warning.getStyleClass().add("danger-text");
            content.getChildren().add(warning);
        }
        alert.getDialogPane().setContent(content);
        fitToContent(alert);
        ((Button) alert.getDialogPane().lookupButton(ok)).setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(cancel)).setDefaultButton(true);

        return alert.showAndWait().filter(b -> b == ok).isPresent();
    }

    private static HBox hintLine(FolderHint hint) {
        Label text = new Label(hint.title() + ". " + hint.advice());
        text.setWrapText(true);
        text.setMaxWidth(420);
        HBox line = new HBox(8, HintBar.chip(hint), text);
        line.setAlignment(Pos.CENTER_LEFT);
        return line;
    }

    static void showNothingToDelete(Window owner, Map<FileNode, String> skipped) {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.initOwner(owner);
        alert.setTitle("Видалення");
        alert.setHeaderText("Видалити не вийде");
        alert.getDialogPane().setContent(new VBox(pathList(skippedLines(skipped))));
        fitToContent(alert);
        alert.showAndWait();
    }

    static void showFailures(Window owner, List<DeleteService.Result> failures) {
        List<String> lines = new ArrayList<>();
        for (DeleteService.Result r : failures) {
            lines.add(pathOf(r) + ": " + r.error());
        }
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.initOwner(owner);
        alert.setTitle("Видалення");
        alert.setHeaderText("Частину файлів не вдалося видалити");
        alert.getDialogPane().setContent(new VBox(pathList(lines)));
        fitToContent(alert);
        alert.showAndWait();
    }

    // A partly deleted folder was replaced by its rescanned tree, the old node is detached.
    private static String pathOf(DeleteService.Result r) {
        return (r.rescanned() != null ? r.rescanned() : r.node()).getPath().toString();
    }

    // Alert measures itself before the theme's paddings apply, which cuts off custom content.
    private static void fitToContent(Alert alert) {
        alert.getDialogPane().setPrefWidth(620);
        alert.getDialogPane().setMinHeight(Region.USE_PREF_SIZE);
        alert.setOnShown(e -> alert.getDialogPane().getScene().getWindow().sizeToScene());
    }

    private static List<String> skippedLines(Map<FileNode, String> skipped) {
        return skipped.entrySet().stream()
                .map(e -> e.getKey().getPath() + ": " + e.getValue())
                .toList();
    }

    private static ListView<String> pathList(List<String> lines) {
        ListView<String> list = new ListView<>();
        list.getItems().setAll(lines);
        list.setFixedCellSize(26);
        double height = Math.min(240, 26 * lines.size() + 8);
        list.setPrefHeight(height);
        list.setMinHeight(height);
        list.setFocusTraversable(false);
        return list;
    }
}
