package com.diskanalyzer.ui;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.service.DeleteService;
import com.diskanalyzer.service.DuplicateFinder;
import com.diskanalyzer.util.Format;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ObservableBooleanValue;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeTableColumn;
import javafx.scene.control.TreeTableView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Function;
import java.util.function.Supplier;

class DuplicatesView extends BorderPane {

    private static final Logger log = LoggerFactory.getLogger(DuplicatesView.class);
    private static final long MIN_SIZE = 1024 * 1024;

    // The first file in a group is the one "Виділити копії" keeps.
    private static final Comparator<FileNode> KEEP_ORDER = Comparator
            .comparingLong(FileNode::getLastModified)
            .thenComparing(f -> f.getPath().toString().length());

    record Entry(DuplicateFinder.Group group, FileNode file) {
    }

    private final DuplicateFinder finder = new DuplicateFinder();
    private final Supplier<FileNode> scanRoot;
    private final TreeTableView<Entry> table = new TreeTableView<>();
    private final TreeItem<Entry> rootItem = new TreeItem<>();
    private final Button search = new Button("Знайти дублікати");
    private final Button cancel = new Button("Скасувати");
    private final Button selectCopies = new Button("Виділити копії");
    private final ProgressBar progress = new ProgressBar();
    private final Label summary = new Label();
    private final BooleanProperty running = new SimpleBooleanProperty();
    private boolean searched;
    private Task<List<DuplicateFinder.Group>> task;

    DuplicatesView(Supplier<FileNode> scanRoot, ObservableBooleanValue blocked) {
        this.scanRoot = scanRoot;

        search.disableProperty().bind(Bindings.or(blocked, running));
        search.setOnAction(e -> start());
        cancel.setVisible(false);
        cancel.managedProperty().bind(cancel.visibleProperty());
        cancel.setOnAction(e -> {
            if (task != null) {
                task.cancel();
            }
        });
        progress.setPrefWidth(160);
        progress.visibleProperty().bind(cancel.visibleProperty());
        progress.managedProperty().bind(progress.visibleProperty());
        selectCopies.setDisable(true);
        selectCopies.setTooltip(new Tooltip(
                "У кожній групі виділяє всі файли, крім найстарішого"));
        selectCopies.setOnAction(e -> selectCopies());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        summary.getStyleClass().add("programs-summary");
        HBox bar = new HBox(8, search, cancel, progress, spacer, summary, selectCopies);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(6, 0, 6, 0));

        setupTable();
        setTop(bar);
        setCenter(table);
        clear("Шукаються файли від 1 МБ з однаковим вмістом серед результатів сканування");
    }

    TreeTableView<Entry> table() {
        return table;
    }

    List<FileNode> selectedNodes() {
        return table.getSelectionModel().getSelectedItems().stream()
                .filter(Objects::nonNull)
                .map(TreeItem::getValue)
                .filter(e -> e != null && e.file() != null)
                .map(Entry::file)
                .toList();
    }

    void invalidate() {
        if (task != null) {
            task.cancel();
        }
        if (searched) {
            clear("Результат сканування змінився, запустіть пошук ще раз");
        }
    }

    void applyDeletion(List<DeleteService.Result> results) {
        Set<FileNode> gone = new HashSet<>();
        for (DeleteService.Result r : results) {
            if (r.outcome() != DeleteService.Outcome.FAILED) {
                gone.add(r.node());
            }
        }
        if (gone.isEmpty() || rootItem.getChildren().isEmpty()) {
            return;
        }
        rootItem.getChildren().removeIf(groupItem -> {
            groupItem.getChildren().removeIf(i -> isGone(i.getValue().file(), gone));
            return groupItem.getChildren().size() < 2;
        });
        List<TreeItem<Entry>> groups = List.copyOf(rootItem.getChildren());
        for (TreeItem<Entry> item : groups) {
            List<FileNode> files = item.getChildren().stream().map(c -> c.getValue().file()).toList();
            DuplicateFinder.Group group = new DuplicateFinder.Group(item.getValue().group().size(), files);
            item.setValue(new Entry(group, null));
            item.getChildren().forEach(c -> c.setValue(new Entry(group, c.getValue().file())));
        }
        updateSummary();
    }

    private static boolean isGone(FileNode file, Set<FileNode> gone) {
        for (FileNode n = file; n != null; n = n.getParent()) {
            if (gone.contains(n)) {
                return true;
            }
        }
        return false;
    }

    private void setupTable() {
        table.setRoot(rootItem);
        table.setShowRoot(false);
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.setColumnResizePolicy(TreeTableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);

        TreeTableColumn<Entry, String> name = column("Ім'я", e -> e.file() == null
                ? Format.count(e.group().files().size(), "копія", "копії", "копій") + " по " + Format.size(e.group().size())
                : e.file().getName());
        name.setPrefWidth(320);
        TreeTableColumn<Entry, String> wasted = column("Зайве", e -> e.file() == null
                ? Format.size(e.group().wasted()) : "");
        wasted.setStyle("-fx-alignment: CENTER-RIGHT;");
        wasted.setPrefWidth(100);
        TreeTableColumn<Entry, String> folder = column("Папка", e -> e.file() == null || e.file().getParent() == null
                ? "" : e.file().getParent().getPath().toString());
        folder.setPrefWidth(480);
        folder.setStyle("-fx-text-overrun: leading-ellipsis;");
        TreeTableColumn<Entry, String> modified = column("Змінено", e -> e.file() == null
                ? "" : Format.date(e.file().getLastModified()));
        modified.setPrefWidth(140);
        table.getColumns().setAll(List.of(name, wasted, folder, modified));
        table.setSortPolicy(t -> false);
    }

    private void start() {
        FileNode root = scanRoot.get();
        if (root == null) {
            clear("Спочатку проскануйте диск або папку");
            return;
        }
        task = new Task<>() {
            @Override
            protected List<DuplicateFinder.Group> call() {
                return finder.find(root, MIN_SIZE, this::isCancelled, (phase, done, total) -> {
                    updateMessage(total > 10_000_000
                            ? phase + ": " + Format.size(done) + " з " + Format.size(total)
                            : phase + ": " + done + " з " + total);
                    updateProgress(done, Math.max(1, total));
                });
            }
        };
        Task<List<DuplicateFinder.Group>> current = task;
        progress.progressProperty().bind(current.progressProperty());
        summary.textProperty().bind(current.messageProperty());
        current.setOnSucceeded(e -> finish(() -> show(current.getValue())));
        current.setOnCancelled(e -> finish(() -> {
            if (rootItem.getChildren().isEmpty()) {
                clear("Пошук скасовано");
            }
        }));
        current.setOnFailed(e -> finish(() -> {
            if (current.getException() instanceof CancellationException) {
                clear("Пошук скасовано");
                return;
            }
            log.error("Duplicate search failed", current.getException());
            clear("Не вдалося знайти дублікати: " + current.getException().getMessage());
        }));
        running.set(true);
        searched = true;
        cancel.setVisible(true);
        selectCopies.setDisable(true);
        rootItem.getChildren().clear();
        Thread.ofVirtual().name("duplicates").start(current);
    }

    private void finish(Runnable then) {
        progress.progressProperty().unbind();
        summary.textProperty().unbind();
        cancel.setVisible(false);
        running.set(false);
        then.run();
    }

    private void show(List<DuplicateFinder.Group> groups) {
        rootItem.getChildren().clear();
        for (DuplicateFinder.Group group : groups) {
            TreeItem<Entry> item = new TreeItem<>(new Entry(group, null));
            group.files().stream()
                    .sorted(KEEP_ORDER)
                    .forEach(f -> item.getChildren().add(new TreeItem<>(new Entry(group, f))));
            item.setExpanded(true);
            rootItem.getChildren().add(item);
        }
        table.setPlaceholder(AppIcon.emptyState("Дублікатів не знайдено", "Файлів від 1 МБ з однаковим вмістом немає"));
        updateSummary();
    }

    private void selectCopies() {
        table.getSelectionModel().clearSelection();
        for (TreeItem<Entry> group : rootItem.getChildren()) {
            List<TreeItem<Entry>> copies = group.getChildren();
            for (int i = 1; i < copies.size(); i++) {
                table.getSelectionModel().select(copies.get(i));
            }
        }
        table.requestFocus();
    }

    private void updateSummary() {
        long wasted = rootItem.getChildren().stream().mapToLong(i -> i.getValue().group().wasted()).sum();
        int groups = rootItem.getChildren().size();
        summary.setText(groups == 0 ? "" : Format.count(groups, "група", "групи", "груп") + ", можна звільнити " + Format.size(wasted));
        selectCopies.setDisable(groups == 0);
    }

    private void clear(String message) {
        rootItem.getChildren().clear();
        table.setPlaceholder(AppIcon.emptyState("Дублікати", message));
        summary.setText("");
        selectCopies.setDisable(true);
    }

    private static TreeTableColumn<Entry, String> column(String title, Function<Entry, String> value) {
        TreeTableColumn<Entry, String> col = new TreeTableColumn<>(title);
        col.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(
                c.getValue().getValue() == null ? "" : value.apply(c.getValue().getValue())));
        return col;
    }
}
