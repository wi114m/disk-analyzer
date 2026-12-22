package com.diskanalyzer.ui;

import com.diskanalyzer.model.CleanupTarget;
import com.diskanalyzer.service.CleanupService;
import com.diskanalyzer.util.Format;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.concurrent.Task;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

class CleanupView extends BorderPane {

    private static final Logger log = LoggerFactory.getLogger(CleanupView.class);

    private final class Row {
        final CleanupTarget target;
        final CheckBox check;
        final Label size = new Label();
        long bytes = -1;

        Row(CleanupTarget target) {
            this.target = target;
            this.check = new CheckBox(target.title());
            check.setSelected(target.selectedByDefault());
            check.selectedProperty().addListener((obs, old, on) -> updateTotal());
            size.getStyleClass().add("cleanup-size");
        }
    }

    private final CleanupService service;
    private final Consumer<List<Path>> onCleaned;
    private final BiConsumer<Map<CleanupTarget, Long>, Boolean> onMeasured;
    private final List<Row> rows = new ArrayList<>();
    private final Label total = new Label();
    private final Label outcome = new Label();
    private final BooleanProperty busy = new SimpleBooleanProperty();
    private boolean measured;
    private boolean outdated;

    CleanupView(CleanupService service, List<CleanupTarget> targets, Consumer<List<Path>> onCleaned,
                BiConsumer<Map<CleanupTarget, Long>, Boolean> onMeasured) {
        this.service = service;
        this.onCleaned = onCleaned;
        this.onMeasured = onMeasured;

        GridPane grid = new GridPane();
        grid.setHgap(16);
        grid.setVgap(4);
        grid.setPadding(new Insets(10, 4, 10, 4));
        ColumnConstraints text = new ColumnConstraints();
        text.setHgrow(Priority.ALWAYS);
        ColumnConstraints right = new ColumnConstraints(110);
        right.setHalignment(HPos.RIGHT);
        grid.getColumnConstraints().setAll(text, right);

        int line = 0;
        for (CleanupTarget target : targets) {
            Row row = new Row(target);
            rows.add(row);
            row.check.disableProperty().bind(busy);
            Label description = new Label(target.description());
            description.getStyleClass().add("cleanup-description");
            description.setWrapText(true);
            VBox cell = new VBox(2, row.check, description);
            cell.setPadding(new Insets(6, 0, 6, 0));
            grid.add(cell, 0, line);
            grid.add(row.size, 1, line);
            line++;
        }

        ScrollPane scroll = new ScrollPane(grid);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("edge-to-edge");

        Button measure = new Button("Оновити розміри");
        measure.disableProperty().bind(busy);
        measure.setOnAction(e -> measure());

        Button clean = new Button("Очистити вибране");
        clean.disableProperty().bind(busy);
        clean.setOnAction(e -> cleanSelected());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox bar = new HBox(8, measure, outcome, spacer, total, clean);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(6, 0, 6, 0));

        setTop(bar);
        setCenter(scroll);
    }

    void showIfNeeded() {
        if (!measured) {
            measure();
        }
    }

    void invalidate() {
        if (busy.get()) {
            outdated = true;
        } else if (measured) {
            measure();
        }
    }

    private void reportSizes(boolean done) {
        Map<CleanupTarget, Long> sizes = new LinkedHashMap<>();
        rows.stream().filter(r -> r.bytes >= 0).forEach(r -> sizes.put(r.target, r.bytes));
        onMeasured.accept(sizes, done);
    }

    private void measure() {
        measured = true;
        outdated = false;
        busy.set(true);
        rows.forEach(r -> {
            r.bytes = -1;
            r.size.setText("...");
        });
        updateTotal();
        Thread.ofVirtual().name("cleanup-measure").start(() -> {
            for (Row row : rows) {
                long bytes = service.measure(row.target);
                Platform.runLater(() -> {
                    row.bytes = bytes;
                    row.size.setText(Format.size(bytes));
                    updateTotal();
                    reportSizes(false);
                });
            }
            Platform.runLater(() -> {
                busy.set(false);
                if (outdated) {
                    measure();
                    return;
                }
                reportSizes(true);
            });
        });
    }

    private void updateTotal() {
        long sum = 0;
        boolean known = true;
        for (Row row : rows) {
            if (row.check.isSelected()) {
                known &= row.bytes >= 0;
                sum += Math.max(0, row.bytes);
            }
        }
        total.setText(known ? "Вибрано " + Format.size(sum) : "Підрахунок...");
    }

    private void cleanSelected() {
        List<Row> selected = rows.stream().filter(r -> r.check.isSelected()).toList();
        if (selected.isEmpty() || !confirm(selected)) {
            return;
        }
        List<CleanupTarget> targets = selected.stream().map(r -> r.target).toList();
        Task<List<CleanupService.Result>> task = new Task<>() {
            @Override
            protected List<CleanupService.Result> call() {
                return targets.stream().map(service::clean).toList();
            }
        };
        task.setOnSucceeded(e -> {
            List<CleanupService.Result> results = task.getValue();
            long freed = results.stream().mapToLong(CleanupService.Result::freed).sum();
            int failed = results.stream().mapToInt(CleanupService.Result::failed).sum();
            boolean trashed = targets.stream().anyMatch(CleanupTarget::toTrash);
            outcome.setText((trashed ? "Прибрано " : "Звільнено ") + Format.size(freed)
                    + (failed > 0 ? ". Пропущено " + Format.count(failed, "елемент", "елементи", "елементів") : ""));
            busy.set(false);
            onCleaned.accept(targets.stream().flatMap(t -> t.paths().stream()).toList());
            measure();
        });
        task.setOnFailed(e -> {
            log.error("Cleanup failed", task.getException());
            outcome.setText("Не вдалося очистити: " + task.getException().getMessage());
            busy.set(false);
        });
        busy.set(true);
        outcome.setText("");
        total.setText("Очищення...");
        Thread.ofVirtual().name("cleanup").start(task);
    }

    private boolean confirm(List<Row> selected) {
        ButtonType ok = new ButtonType("Очистити", ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType("Скасувати", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "", ok, cancel);
        alert.initOwner(getScene().getWindow());
        alert.setTitle("Очищення");
        long sum = selected.stream().mapToLong(r -> Math.max(0, r.bytes)).sum();
        alert.setHeaderText("Очистити вибране, близько " + Format.size(sum) + "?");

        VBox content = new VBox(4);
        for (Row row : selected) {
            String size = row.bytes >= 0 ? Format.size(row.bytes) : "?";
            String where = row.target.toTrash() ? ", у кошик" : "";
            content.getChildren().add(new Label(row.target.title() + "    " + size + where));
        }
        boolean permanent = selected.stream().anyMatch(r -> !r.target.toTrash());
        if (permanent) {
            Label warning = new Label("Усе, крім позначеного «у кошик», видаляється назавжди. "
                    + "Файли, зайняті іншими програмами, буде пропущено.");
            warning.setWrapText(true);
            warning.getStyleClass().add("danger-text");
            content.getChildren().add(warning);
        }
        content.setPadding(new Insets(4, 0, 0, 0));
        alert.getDialogPane().setContent(content);
        alert.getDialogPane().setPrefWidth(520);
        ((Button) alert.getDialogPane().lookupButton(ok)).setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(cancel)).setDefaultButton(true);
        return alert.showAndWait().filter(b -> b == ok).isPresent();
    }
}
