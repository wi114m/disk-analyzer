package com.diskanalyzer.ui;

import com.diskanalyzer.model.CleanupTarget;
import com.diskanalyzer.model.CleanupTarget.Kind;
import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.service.FolderHints;
import com.diskanalyzer.service.SteamApps;
import com.diskanalyzer.util.Format;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

class OverviewView extends ScrollPane {

    private static final long MIN_SIZE = 200L * 1024 * 1024;
    private static final int LINKS_PER_GROUP = 4;

    private record Entry(long size, Node node) {
    }

    private final FolderHints hints;
    private final Runnable openCleanup;
    private final Consumer<FileNode> reveal;

    private final Label headline = new Label();
    private final Label subline = new Label();
    private final VBox safeRows = new VBox();
    private final VBox reviewRows = new VBox();
    private final Button clean = new Button("Перейти до очищення");
    private final Hyperlink otherDrives = new Hyperlink();

    private List<FolderHints.Group> groups = List.of();
    private Map<CleanupTarget, Long> sizes = Map.of();
    private Path drive;
    private boolean measuring = true;

    OverviewView(FolderHints hints, Runnable openCleanup, Consumer<FileNode> reveal) {
        this.hints = hints;
        this.openCleanup = openCleanup;
        this.reveal = reveal;

        headline.getStyleClass().add("overview-headline");
        subline.getStyleClass().add("hint-muted");
        subline.setWrapText(true);

        clean.getStyleClass().add("accent");
        clean.setMinWidth(USE_PREF_SIZE);
        clean.setOnAction(e -> openCleanup.run());
        clean.managedProperty().bind(clean.visibleProperty());
        otherDrives.setOnAction(e -> openCleanup.run());
        otherDrives.managedProperty().bind(otherDrives.visibleProperty());

        VBox titles = new VBox(4, headline, subline, otherDrives);
        HBox.setHgrow(titles, Priority.ALWAYS);
        HBox top = new HBox(16, titles, clean);
        top.setAlignment(Pos.CENTER_LEFT);
        top.getStyleClass().add("overview-card");

        VBox box = new VBox(14, top,
                section("Можна очистити одразу", safeRows),
                section("Варто переглянути", reviewRows));
        box.setPadding(new Insets(12, 6, 12, 2));
        setContent(box);
        setFitToWidth(true);
        getStyleClass().add("edge-to-edge");
        rebuild();
    }

    void showScan(FileNode root, Collection<CleanupTarget> targets) {
        drive = root == null ? null : root.getPath().getRoot();
        List<Path> covered = targets.stream().flatMap(t -> t.paths().stream()).toList();
        groups = root == null ? List.of() : hints.suggestions(root, MIN_SIZE, covered);
        rebuild();
    }

    void showCleanup(Map<CleanupTarget, Long> measured, boolean done) {
        sizes = measured;
        measuring = !done;
        rebuild();
    }

    private void rebuild() {
        List<Entry> safe = new ArrayList<>();
        List<Entry> review = new ArrayList<>();
        long elsewhere = 0;
        for (Map.Entry<CleanupTarget, Long> e : sizes.entrySet()) {
            CleanupTarget target = e.getKey();
            long size = e.getValue();
            boolean isSafe = target.selectedByDefault();
            if (size == 0 || (!isSafe && size < MIN_SIZE)) {
                continue;
            }
            if (drive == null || target.isOn(drive)) {
                (isSafe ? safe : review).add(new Entry(size, cleanupRow(target, size)));
            } else if (isSafe) {
                elsewhere += size;
            }
        }
        groups.forEach(g -> review.add(new Entry(g.size(), groupRow(g))));

        long safeSize = safe.stream().mapToLong(Entry::size).sum();
        headline.setText(measuring ? "Рахуємо, скільки можна звільнити..."
                : safeSize == 0 ? where() + "немає тимчасових файлів і кешів"
                : where() + "можна звільнити близько " + Format.size(safeSize));
        subline.setText(!measuring && safeSize == 0
                ? "Місце тут займають ваші файли та програми." + (review.isEmpty() ? "" : " Великі відомі папки показані нижче.")
                : "Це тимчасові файли й кеші, вони створюються знову. Нижче є більші папки, "
                + "які варто переглянути самостійно.");
        clean.setVisible(safeSize > 0);
        otherDrives.setText("Ще " + Format.size(elsewhere) + " можна очистити на інших дисках");
        otherDrives.setVisible(!measuring && elsewhere > 0);

        fill(safeRows, safe, measuring ? "Підрахунок..." : "Тимчасових файлів і кешів немає");
        fill(reviewRows, review, drive != null ? "Великих відомих папок не знайдено. Перегляньте вкладку «Дерево»"
                : "Проскануйте диск, щоб побачити ігри, редактори, моделі та інші великі папки");
    }

    private String where() {
        return drive == null ? "На комп'ютері " : "На диску " + letter(drive) + " ";
    }

    private static String letter(Path path) {
        return path.getRoot().toString().replace("\\", "");
    }

    private static void fill(VBox box, List<Entry> entries, String emptyText) {
        if (entries.isEmpty()) {
            Label empty = new Label(emptyText);
            empty.getStyleClass().add("hint-muted");
            box.getChildren().setAll(empty);
            return;
        }
        box.getChildren().setAll(entries.stream()
                .sorted(Comparator.comparingLong(Entry::size).reversed())
                .map(Entry::node)
                .toList());
    }

    private Node cleanupRow(CleanupTarget target, long size) {
        Hyperlink open = new Hyperlink("Відкрити «Очищення»");
        open.setOnAction(e -> openCleanup.run());
        String where = target.kind() == Kind.RECYCLE_BIN ? "усі диски"
                : target.paths().stream().map(OverviewView::letter)
                        .distinct().collect(Collectors.joining(", "));
        return row(new Label(target.title()), target.description() + " (" + where + ")", size, open);
    }

    private Node groupRow(FolderHints.Group group) {
        FlowPane links = new FlowPane(12, 0);
        for (FileNode node : group.nodes().stream().limit(LINKS_PER_GROUP).toList()) {
            Hyperlink link = new Hyperlink(linkText(node) + "  " + Format.size(node.getSize()));
            link.setOnAction(e -> reveal.accept(node));
            links.getChildren().add(link);
        }
        int more = group.nodes().size() - LINKS_PER_GROUP;
        if (more > 0) {
            Label rest = new Label("і ще " + more);
            rest.getStyleClass().add("hint-muted");
            links.getChildren().add(rest);
        }
        HBox title = new HBox(8, new Label(group.hint().title()), HintBar.chip(group.hint()));
        title.setAlignment(Pos.CENTER_LEFT);
        return row(title, group.hint().advice(), group.size(), links);
    }

    // Names like node_modules say nothing without the folder they are in.
    private static String linkText(FileNode node) {
        FileNode parent = node.getParent();
        if (SteamApps.isWorkshopFolder(node.getPath())) {
            return SteamApps.nameOf(node.getPath());
        }
        boolean generic = node.getName().equalsIgnoreCase("node_modules");
        return generic && parent != null && !parent.isRoot() ? parent.getName() + "\\" + node.getName() : node.getName();
    }

    private static Node row(Node title, String description, long size, Node links) {
        title.getStyleClass().add("overview-title");
        Label text = new Label(description);
        text.getStyleClass().add("hint-muted");
        text.setWrapText(true);
        VBox left = new VBox(2, title, text, links);
        HBox.setHgrow(left, Priority.ALWAYS);
        Label sizeLabel = new Label(Format.size(size));
        sizeLabel.getStyleClass().add("overview-size");
        sizeLabel.setMinWidth(USE_PREF_SIZE);
        HBox row = new HBox(16, left, sizeLabel);
        row.getStyleClass().add("overview-row");
        return row;
    }

    private static Node section(String title, VBox rows) {
        Label label = new Label(title);
        label.getStyleClass().add("overview-section");
        return new VBox(4, label, rows);
    }
}
