package com.diskanalyzer.ui;

import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.VBox;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

final class AppIcon {

    private static final int[] SIZES = {16, 24, 32, 48, 64, 128, 256};

    private AppIcon() {
    }

    static List<Image> images() {
        return Arrays.stream(SIZES).mapToObj(AppIcon::image).toList();
    }

    static ImageView view(int size) {
        ImageView view = new ImageView(image(size));
        view.setFitWidth(size);
        view.setFitHeight(size);
        view.setSmooth(true);
        return view;
    }

    static Node emptyState(String title, String hint) {
        ImageView icon = view(64);
        icon.setOpacity(0.35);
        Label titleLabel = new Label(title);
        titleLabel.getStyleClass().add("empty-title");
        Label hintLabel = new Label(hint);
        hintLabel.getStyleClass().add("empty-hint");
        hintLabel.setWrapText(true);
        VBox box = new VBox(10, icon, titleLabel, hintLabel);
        box.getStyleClass().add("empty-state");
        box.setMaxWidth(420);
        return box;
    }

    private static Image image(int size) {
        return new Image(Objects.requireNonNull(
                AppIcon.class.getResource("/icons/app-" + size + ".png")).toExternalForm());
    }
}
