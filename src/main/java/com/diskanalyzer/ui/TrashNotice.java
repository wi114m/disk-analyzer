package com.diskanalyzer.ui;

import com.diskanalyzer.service.RecycleBin;
import com.diskanalyzer.util.Format;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;

class TrashNotice extends HBox {

    private final Runnable onEmptied;
    private final Label text = new Label();
    private final Button empty = new Button("Очистити кошик...");
    private long size;

    TrashNotice(Runnable onEmptied) {
        super(10);
        this.onEmptied = onEmptied;
        text.setWrapText(true);
        empty.setMinWidth(Region.USE_PREF_SIZE);
        empty.setOnAction(e -> confirmAndEmpty());
        Button close = new Button("Пізніше");
        close.setMinWidth(Region.USE_PREF_SIZE);
        close.setOnAction(e -> setVisible(false));
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        getChildren().setAll(text, spacer, empty, close);
        setAlignment(Pos.CENTER_LEFT);
        getStyleClass().add("trash-notice");
        managedProperty().bind(visibleProperty());
        setVisible(false);
    }

    void update() {
        Thread.ofVirtual().start(() -> {
            long bytes = RecycleBin.size();
            Platform.runLater(() -> {
                size = bytes;
                text.setText("У кошику " + Format.size(bytes) + ". Місце на диску звільниться після його очищення.");
                empty.setDisable(false);
                setVisible(bytes > 0);
            });
        });
    }

    private void confirmAndEmpty() {
        ButtonType ok = new ButtonType("Очистити кошик", ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType("Скасувати", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.WARNING,
                "Буде видалено назавжди все, що лежить у кошику на всіх дисках, а не лише останні файли.", ok, cancel);
        alert.initOwner(getScene().getWindow());
        alert.setTitle("Кошик");
        alert.setHeaderText("Очистити кошик (" + Format.size(size) + ")?");
        ((Button) alert.getDialogPane().lookupButton(ok)).setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(cancel)).setDefaultButton(true);
        if (alert.showAndWait().filter(b -> b == ok).isEmpty()) {
            return;
        }
        empty.setDisable(true);
        text.setText("Очищення кошика...");
        Thread.ofVirtual().name("empty-bin").start(() -> {
            RecycleBin.empty();
            Platform.runLater(() -> {
                update();
                onEmptied.run();
            });
        });
    }
}
