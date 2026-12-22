package com.diskanalyzer.ui;

import com.diskanalyzer.model.CleanupTarget;
import com.diskanalyzer.model.DriveInfo;
import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.ScanResult;
import com.diskanalyzer.service.CleanupService;
import com.diskanalyzer.service.DeleteService;
import com.diskanalyzer.service.FileStats;
import com.diskanalyzer.service.FolderHints;
import com.diskanalyzer.service.ProgramsService;
import com.diskanalyzer.util.Format;
import com.diskanalyzer.util.WinUtil;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Separator;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToolBar;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeItem;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Window;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public class MainView extends BorderPane {

    private static final Logger log = LoggerFactory.getLogger(MainView.class);

    private final MainViewModel model;
    private final ListView<DriveInfo> driveList = new ListView<>();
    private final FolderHints hints = FolderHints.load();
    private final FileTable table = new FileTable(hints);
    private final HintBar tableHint = new HintBar(hints);
    private final MapTab mapTab = new MapTab(hints);
    private final TopFilesTable topFiles = new TopFilesTable(hints);
    private final TypesView types = new TypesView();
    private final Label headerTitle = new Label();
    private final Label headerMeta = new Label();
    private final VBox header = new VBox(2, headerTitle, headerMeta);
    private final Tab topTab = new Tab("Топ-50 файлів", topFiles);
    private final Tab typesTab = new Tab("За типами", types);
    private final TabPane tabs = new TabPane();
    private final ProgramsView programs = new ProgramsView(new ProgramsService(), this::scannedSize);
    private final Tab programsTab = new Tab("Програми", programs);
    private final Tab treeTab = new Tab("Дерево");
    private final CleanupService cleanupService = new CleanupService();
    private final List<CleanupTarget> cleanupTargets = CleanupService.defaultTargets();
    private final Tab cleanupTab = new Tab("Очищення");
    private final OverviewView overview = new OverviewView(hints,
            () -> tabs.getSelectionModel().select(cleanupTab), this::reveal);
    private final Tab overviewTab = new Tab("Огляд", overview);
    private final CleanupView cleanup = new CleanupView(cleanupService, cleanupTargets, this::onCleaned,
            overview::showCleanup);
    private final TrashNotice trashNotice = new TrashNotice(this::onTrashEmptied);
    private final DuplicatesView duplicates;
    private final Tab duplicatesTab;
    private boolean statsDirty = true;
    private boolean overviewDirty = true;
    private Path selectedDrive;

    public MainView(MainViewModel model, boolean dark, Consumer<Boolean> onThemeChange) {
        this.model = model;
        duplicates = new DuplicatesView(
                () -> model.resultProperty().get() == null ? null : model.resultProperty().get().root(),
                model.scanningProperty().or(model.deletingProperty()));
        duplicatesTab = new Tab("Дублікати", duplicates);
        getStyleClass().add("main-view");
        setTop(buildToolBar(dark, onThemeChange));
        setLeft(buildDrivePane());
        setCenter(buildCenter());
        setBottom(new VBox(trashNotice, buildStatusBar()));

        table.setContextMenu(buildContextMenu(table::selectedNodes));
        table.setOnKeyPressed(e -> onDeleteKey(e, table.selectedNodes()));
        topFiles.setContextMenu(buildContextMenu(topFiles::selectedNodes));
        topFiles.setOnKeyPressed(e -> onDeleteKey(e, topFiles.selectedNodes()));
        duplicates.table().setContextMenu(buildContextMenu(duplicates::selectedNodes));
        duplicates.table().setOnKeyPressed(e -> onDeleteKey(e, duplicates.selectedNodes()));
        setupMapMenu();

        table.getSelectionModel().selectedItemProperty().addListener((obs, old, item) ->
                tableHint.show(item == null ? null : item.getValue()));
        model.scanningProperty().addListener((obs, old, scanning) -> {
            if (!scanning) {
                cleanup.invalidate();
            }
        });
        model.resultProperty().addListener((obs, old, result) -> showResult(result));
        cleanup.showIfNeeded();
    }

    private ToolBar buildToolBar(boolean dark, Consumer<Boolean> onThemeChange) {
        HBox brand = new HBox(8, AppIcon.view(24), new Label("Disk Analyzer"));
        brand.setAlignment(Pos.CENTER_LEFT);
        brand.getStyleClass().add("brand");

        Button scanDrive = new Button("Сканувати диск");
        scanDrive.getStyleClass().add("accent");
        scanDrive.disableProperty().bind(model.scanningProperty().or(model.deletingProperty())
                .or(driveList.getSelectionModel().selectedItemProperty().isNull()));
        scanDrive.setOnAction(e -> scanSelectedDrive());

        Button scanFolder = new Button("Сканувати папку...");
        scanFolder.disableProperty().bind(model.scanningProperty().or(model.deletingProperty()));
        scanFolder.setOnAction(e -> chooseFolder());

        Button cancel = new Button("Скасувати");
        cancel.visibleProperty().bind(model.scanningProperty());
        cancel.managedProperty().bind(cancel.visibleProperty());
        cancel.setOnAction(e -> model.cancel());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        Button fastScan = new Button("Пришвидшити сканування");
        fastScan.getStyleClass().add("fast-scan");
        fastScan.setTooltip(new Tooltip("Перезапустити з правами адміністратора: диск сканується за кілька секунд, "
                + "а системні папки не пропускаються"));
        fastScan.setOnAction(e -> restartAsAdmin());
        fastScan.disableProperty().bind(model.scanningProperty().or(model.deletingProperty()));
        fastScan.setVisible(!model.isAdmin());
        fastScan.setManaged(!model.isAdmin());

        ToggleButton theme = new ToggleButton("Темна тема");
        theme.setSelected(dark);
        theme.selectedProperty().addListener((obs, old, on) -> onThemeChange.accept(on));

        ToolBar bar = new ToolBar(brand, new Separator(Orientation.VERTICAL), scanDrive, scanFolder, cancel,
                spacer, fastScan, new Separator(Orientation.VERTICAL), theme);
        bar.getStyleClass().add("main-toolbar");
        return bar;
    }

    private VBox buildDrivePane() {
        Label title = new Label("Диски");
        title.getStyleClass().add("pane-title");

        driveList.setItems(model.getDrives());
        driveList.setCellFactory(l -> new DriveCell());
        driveList.getSelectionModel().selectedItemProperty().addListener((obs, old, drive) -> {
            if (drive != null) {
                selectedDrive = drive.root();
            }
        });
        model.getDrives().addListener((ListChangeListener<DriveInfo>) c -> Platform.runLater(this::restoreDrive));
        driveList.setFixedCellSize(Region.USE_COMPUTED_SIZE);
        driveList.setOnMouseClicked(e -> {
            if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2) {
                scanSelectedDrive();
            }
        });
        MenuItem fullScan = new MenuItem("Сканувати повністю");
        fullScan.setOnAction(e -> scanSelectedDrive(true));
        fullScan.disableProperty().bind(model.scanningProperty().or(model.deletingProperty())
                .or(driveList.getSelectionModel().selectedItemProperty().isNull()));
        driveList.setContextMenu(new ContextMenu(fullScan));
        VBox.setVgrow(driveList, Priority.ALWAYS);

        Button refresh = new Button("Оновити");
        refresh.setMaxWidth(Double.MAX_VALUE);
        refresh.setOnAction(e -> model.refreshDrives());

        VBox box = new VBox(8, title, driveList, refresh);
        box.setPadding(new Insets(14, 10, 10, 10));
        box.setPrefWidth(260);
        box.getStyleClass().add("drive-pane");
        return box;
    }

    private void restoreDrive() {
        List<DriveInfo> drives = model.getDrives();
        drives.stream().filter(d -> d.root().equals(selectedDrive)).findFirst()
                .or(() -> drives.stream().findFirst())
                .ifPresent(driveList.getSelectionModel()::select);
    }

    private VBox buildCenter() {
        header.getStyleClass().add("scan-header");
        headerTitle.getStyleClass().add("scan-title");
        headerMeta.getStyleClass().add("scan-meta");
        header.setVisible(false);
        header.managedProperty().bind(header.visibleProperty());

        BorderPane tree = new BorderPane(table);
        tree.setBottom(tableHint);
        treeTab.setContent(tree);
        cleanupTab.setContent(cleanup);
        Tab mapTabItem = new Tab("Карта", mapTab);
        tabs.getTabs().setAll(overviewTab, treeTab, mapTabItem, topTab, typesTab, duplicatesTab,
                cleanupTab, programsTab);
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        tabs.getSelectionModel().selectedItemProperty().addListener((obs, old, tab) -> {
            updateStatsIfShown();
            updateOverviewIfShown();
            if (tab == programsTab) {
                programs.showIfNeeded();
            } else if (tab == cleanupTab) {
                cleanup.showIfNeeded();
            }
        });
        VBox.setVgrow(tabs, Priority.ALWAYS);

        VBox box = new VBox(10, header, tabs);
        box.setPadding(new Insets(14, 14, 8, 14));
        return box;
    }

    private HBox buildStatusBar() {
        ProgressBar progress = new ProgressBar(ProgressBar.INDETERMINATE_PROGRESS);
        progress.setPrefWidth(140);
        progress.visibleProperty().bind(model.scanningProperty());
        progress.managedProperty().bind(progress.visibleProperty());

        Label status = new Label();
        status.textProperty().bind(model.statusProperty());
        status.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(status, Priority.ALWAYS);

        HBox bar = new HBox(10, progress, status);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(6, 10, 6, 10));
        bar.getStyleClass().add("status-bar");
        return bar;
    }

    private ContextMenu buildContextMenu(Supplier<List<FileNode>> selection) {
        MenuItem open = new MenuItem("Відкрити в Провіднику");
        open.setOnAction(e -> selection.get().forEach(n -> WinUtil.showInExplorer(n.getPath(), !n.isAggregate())));

        MenuItem copy = new MenuItem("Копіювати шлях");
        copy.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(selection.get().stream()
                    .map(n -> n.getPath().toString())
                    .distinct()
                    .collect(Collectors.joining(System.lineSeparator())));
            Clipboard.getSystemClipboard().setContent(content);
        });

        MenuItem trash = new MenuItem("Перемістити в кошик");
        trash.setOnAction(e -> delete(selection.get(), true));

        MenuItem erase = new MenuItem("Видалити назавжди");
        erase.setOnAction(e -> delete(selection.get(), false));

        ContextMenu menu = new ContextMenu(open, copy, new SeparatorMenuItem(), trash, erase);
        menu.setOnShowing(e -> {
            boolean empty = selection.get().isEmpty();
            boolean busy = model.scanningProperty().get() || model.deletingProperty().get();
            open.setDisable(empty);
            copy.setDisable(empty);
            trash.setDisable(empty || busy);
            erase.setDisable(empty || busy);
        });
        return menu;
    }

    private void setupMapMenu() {
        TreemapView map = mapTab.map();
        List<FileNode> picked = new ArrayList<>();
        ContextMenu menu = buildContextMenu(() -> List.copyOf(picked));
        map.setOnContextMenuRequested(e -> {
            FileNode node = map.nodeAt(e.getX(), e.getY());
            picked.clear();
            if (node != null) {
                picked.add(node);
                menu.show(map, e.getScreenX(), e.getScreenY());
            }
        });
        map.setOnMousePressed(e -> menu.hide());
    }

    private void onDeleteKey(KeyEvent e, List<FileNode> selection) {
        if (e.getCode() == KeyCode.DELETE) {
            delete(selection, !e.isShiftDown());
        }
    }

    private void delete(List<FileNode> selection, boolean toTrash) {
        if (selection.isEmpty() || model.scanningProperty().get() || model.deletingProperty().get()) {
            return;
        }
        Window window = getScene().getWindow();
        DeleteService.Plan plan = model.planDelete(selection, toTrash);
        if (plan.targets().isEmpty()) {
            Dialogs.showNothingToDelete(window, plan.skipped());
            return;
        }
        if (!Dialogs.confirmDelete(window, plan, toTrash, hints)) {
            return;
        }
        Map<FileNode, TreeItem<FileNode>> items = new HashMap<>();
        for (FileNode node : plan.targets()) {
            TreeItem<FileNode> item = table.findItem(node);
            if (item != null) {
                items.put(node, item);
            }
        }
        model.delete(plan, toTrash, results -> {
            table.applyDeletion(items, results);
            duplicates.applyDeletion(results);
            mapTab.refresh();
            markChanged();
            cleanup.invalidate();
            if (toTrash) {
                trashNotice.update();
            }
            showHeader(model.resultProperty().get());
            List<DeleteService.Result> failed = results.stream()
                    .filter(r -> r.outcome() != DeleteService.Outcome.DELETED)
                    .toList();
            if (!failed.isEmpty()) {
                Dialogs.showFailures(window, failed);
            }
        });
    }

    private void markChanged() {
        statsDirty = true;
        overviewDirty = true;
        programs.rescanSizes();
        updateStatsIfShown();
        updateOverviewIfShown();
    }

    private void updateOverviewIfShown() {
        if (!overviewDirty || tabs.getSelectionModel().getSelectedItem() != overviewTab) {
            return;
        }
        overviewDirty = false;
        ScanResult result = model.resultProperty().get();
        overview.showScan(result == null ? null : result.root(), cleanupTargets);
    }

    private void reveal(FileNode node) {
        tabs.getSelectionModel().select(treeTab);
        table.reveal(node);
    }

    private void onTrashEmptied() {
        model.refreshDrives();
        cleanup.invalidate();
    }

    private void updateStatsIfShown() {
        ScanResult result = model.resultProperty().get();
        Tab shown = tabs.getSelectionModel().getSelectedItem();
        if (shown != topTab && shown != typesTab) {
            if (statsDirty) {
                topFiles.getItems().clear();
            }
            return;
        }
        if (!statsDirty) {
            return;
        }
        statsDirty = false;
        if (result == null) {
            topFiles.getItems().clear();
            types.show(List.of());
            return;
        }
        topFiles.show(FileStats.topFiles(result.root(), 50));
        types.show(FileStats.byCategory(result.root()));
    }

    private void scanSelectedDrive() {
        scanSelectedDrive(false);
    }

    private void scanSelectedDrive(boolean full) {
        DriveInfo drive = driveList.getSelectionModel().getSelectedItem();
        if (drive != null) {
            model.scan(drive.root(), full);
        }
    }

    private void restartAsAdmin() {
        try {
            WinUtil.restartElevated();
            Platform.exit();
        } catch (IOException e) {
            log.info("Restart as admin did not happen: {}", e.toString());
        }
    }

    private void chooseFolder() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Виберіть папку");
        Window window = getScene().getWindow();
        File dir = chooser.showDialog(window);
        if (dir != null) {
            model.scan(dir.toPath());
        }
    }

    private OptionalLong scannedSize(Path path) {
        ScanResult result = model.resultProperty().get();
        FileNode node = result == null ? null : result.root().find(path);
        return node == null ? OptionalLong.empty() : OptionalLong.of(node.getSize());
    }

    private void onCleaned(List<Path> folders) {
        model.refreshDrives();
        trashNotice.update();
        model.refreshFolders(folders, () -> {
            ScanResult result = model.resultProperty().get();
            // Cleanup can touch many folders at once, so rebuild the tree instead of patching it.
            table.show(result.root());
            mapTab.refresh();
            duplicates.invalidate();
            markChanged();
            showHeader(result);
        });
    }

    private void showResult(ScanResult result) {
        duplicates.invalidate();
        if (result == null) {
            header.setVisible(false);
            table.show(null);
            mapTab.show(null);
            markChanged();
            return;
        }
        showHeader(result);
        selectedDrive = result.root().getPath().getRoot();
        restoreDrive();
        table.show(result.root());
        mapTab.show(result.root());
        markChanged();
    }

    private void showHeader(ScanResult result) {
        FileNode root = result.root();
        headerTitle.setText(root.getPath().toString());
        headerMeta.setText(Format.size(root.getSize()) + ", " + Format.files(root.getFileCount())
                + ", проскановано " + Format.date(result.startedAt().toEpochMilli()));
        header.setVisible(true);
    }
}
