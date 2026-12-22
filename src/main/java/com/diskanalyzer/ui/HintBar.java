package com.diskanalyzer.ui;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.FolderHint;
import com.diskanalyzer.service.FolderHints;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.util.Locale;
import java.util.Optional;

class HintBar extends HBox {

    private final FolderHints hints;
    private final Label text = new Label();

    HintBar(FolderHints hints) {
        super(8);
        this.hints = hints;
        text.setWrapText(true);
        text.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(text, Priority.ALWAYS);
        setAlignment(Pos.CENTER_LEFT);
        setPadding(new Insets(8, 4, 4, 4));
        setMinHeight(36);
        show(null);
    }

    void show(FileNode node) {
        getChildren().setAll(text);
        text.getStyleClass().remove("hint-muted");
        Optional<FolderHint> hint = node == null ? Optional.empty() : hints.explain(node);
        if (hint.isPresent()) {
            getChildren().addFirst(chip(hint.get()));
            text.setText(hint.get().title() + ". " + hint.get().advice());
            return;
        }
        text.getStyleClass().add("hint-muted");
        if (node == null || (node.isRoot() && node.getPath().getParent() == null)) {
            text.setText("Виберіть папку, щоб дізнатися, що це і чи можна її видаляти");
        } else if (node.isAggregate()) {
            text.setText("Файли, менші за 1 МБ, показані одним рядком");
        } else {
            text.setText("Пояснення немає. Перевірте вміст, перш ніж видаляти");
        }
    }

    static Label chip(FolderHint hint) {
        Label chip = new Label(hint.verdict().label());
        chip.getStyleClass().addAll("hint-chip", "hint-" + hint.verdict().name().toLowerCase(Locale.ROOT));
        chip.setMinWidth(USE_PREF_SIZE);
        return chip;
    }
}
