package com.diskanalyzer.ui;

import com.diskanalyzer.model.DriveInfo;
import com.diskanalyzer.util.Format;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ProgressBar;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.util.Locale;

class DriveCell extends ListCell<DriveInfo> {

    private final Label name = new Label();
    private final Label percent = new Label();
    private final ProgressBar bar = new ProgressBar();
    private final Label details = new Label();
    private final VBox box;

    DriveCell() {
        getStyleClass().add("drive-cell");
        name.getStyleClass().add("drive-name");
        percent.getStyleClass().add("drive-percent");
        details.getStyleClass().add("drive-details");
        bar.getStyleClass().add("drive-bar");
        bar.setMaxWidth(Double.MAX_VALUE);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox top = new HBox(6, name, spacer, percent);
        top.setAlignment(Pos.BASELINE_LEFT);
        box = new VBox(6, top, bar, details);
        box.getStyleClass().add("drive-card");
    }

    @Override
    protected void updateItem(DriveInfo drive, boolean empty) {
        super.updateItem(drive, empty);
        if (empty || drive == null) {
            setGraphic(null);
            return;
        }
        name.setText(drive.displayName());
        percent.setText(String.format(Locale.ROOT, "%.0f%%", drive.usedRatio() * 100));
        bar.setProgress(drive.usedRatio());
        boolean full = drive.usedRatio() > 0.9;
        bar.getStyleClass().remove("full");
        percent.getStyleClass().remove("full");
        if (full) {
            bar.getStyleClass().add("full");
            percent.getStyleClass().add("full");
        }
        details.setText(Format.size(drive.free()) + " вільно з " + Format.size(drive.total()));
        setGraphic(box);
    }

    // AtlantaFX gives list cells a fixed height, which cuts off the card.
    @Override
    protected double computePrefHeight(double width) {
        if (getGraphic() == null) {
            return super.computePrefHeight(width);
        }
        return snappedTopInset() + box.prefHeight(width) + snappedBottomInset();
    }
}
