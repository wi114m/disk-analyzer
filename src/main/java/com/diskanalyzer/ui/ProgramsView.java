package com.diskanalyzer.ui;

import com.diskanalyzer.model.InstalledProgram;
import com.diskanalyzer.service.ProgramsService;
import com.diskanalyzer.util.Format;
import com.diskanalyzer.util.WinUtil;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.collections.transformation.SortedList;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Function;

class ProgramsView extends BorderPane {

    private static final Logger log = LoggerFactory.getLogger(ProgramsView.class);
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    record Row(InstalledProgram program, long size, boolean fromScan) {
    }

    private final ProgramsService service;
    private final Function<Path, OptionalLong> scannedSize;
    private final ObservableList<Row> rows = FXCollections.observableArrayList();
    private final FilteredList<Row> filtered = new FilteredList<>(rows);
    private final TableView<Row> table = new TableView<>();
    private final TextField search = new TextField();
    private final Label summary = new Label();
    private boolean loaded;

    ProgramsView(ProgramsService service, Function<Path, OptionalLong> scannedSize) {
        this.service = service;
        this.scannedSize = scannedSize;

        search.setPromptText("Пошук за назвою або видавцем");
        search.setPrefWidth(320);
        search.textProperty().addListener((obs, old, text) -> applyFilter(text));

        Button refresh = new Button("Оновити");
        refresh.setOnAction(e -> load());

        Button uninstall = new Button("Видалити");
        uninstall.disableProperty().bind(table.getSelectionModel().selectedItemProperty().isNull());
        uninstall.setOnAction(e -> uninstallSelected());

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        summary.getStyleClass().add("programs-summary");

        HBox bar = new HBox(8, search, refresh, spacer, summary, uninstall);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(6, 0, 6, 0));

        setupTable();
        setTop(bar);
        setCenter(table);
    }

    void showIfNeeded() {
        if (!loaded) {
            load();
        }
    }

    void rescanSizes() {
        if (loaded) {
            rows.setAll(rows.stream().map(r -> toRow(r.program())).toList());
            updateSummary();
        }
    }

    private void setupTable() {
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPlaceholder(new Label("Завантаження..."));

        TableColumn<Row, String> name = text("Назва", r -> r.program().name());
        name.setPrefWidth(320);
        TableColumn<Row, String> publisher = text("Видавець", r -> r.program().publisher());
        publisher.setPrefWidth(200);
        TableColumn<Row, String> version = text("Версія", r -> r.program().version());
        version.setPrefWidth(110);

        TableColumn<Row, Row> size = new TableColumn<>("Розмір");
        size.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(c.getValue()));
        size.setComparator((a, b) -> Long.compare(a.size(), b.size()));
        Tooltip scanHint = new Tooltip("Програма не вказала розмір, це розмір її папки за останнім скануванням");
        size.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(Row row, boolean empty) {
                super.updateItem(row, empty);
                getStyleClass().remove("scan-size");
                setTooltip(null);
                if (empty || row == null || row.size() <= 0) {
                    setText(null);
                    return;
                }
                setText(Format.size(row.size()));
                if (row.fromScan()) {
                    getStyleClass().add("scan-size");
                    setTooltip(scanHint);
                }
            }
        });
        size.setStyle("-fx-alignment: CENTER-RIGHT;");
        size.setPrefWidth(110);
        size.setSortType(TableColumn.SortType.DESCENDING);

        TableColumn<Row, String> date = text("Встановлено",
                r -> r.program().installDate() == null ? "" : DATE.format(r.program().installDate()));
        date.setPrefWidth(110);
        TableColumn<Row, String> location = text("Розташування", r -> r.program().installLocation());
        location.setPrefWidth(300);

        table.getColumns().setAll(List.of(name, publisher, version, size, date, location));
        SortedList<Row> sorted = new SortedList<>(filtered);
        sorted.comparatorProperty().bind(table.comparatorProperty());
        table.setItems(sorted);
        table.getSortOrder().setAll(List.of(size));

        table.setRowFactory(t -> {
            TableRow<Row> row = new TableRow<>();
            row.setOnMouseClicked(e -> {
                if (e.getButton() == MouseButton.PRIMARY && e.getClickCount() == 2 && !row.isEmpty()) {
                    openLocation(row.getItem());
                }
            });
            return row;
        });

        MenuItem open = new MenuItem("Відкрити розташування");
        open.setOnAction(e -> selected().ifPresent(this::openLocation));
        MenuItem copy = new MenuItem("Копіювати команду видалення");
        copy.setOnAction(e -> selected().ifPresent(r -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(r.program().uninstallString());
            Clipboard.getSystemClipboard().setContent(content);
        }));
        MenuItem uninstall = new MenuItem("Видалити");
        uninstall.setOnAction(e -> uninstallSelected());
        ContextMenu menu = new ContextMenu(open, copy, uninstall);
        menu.setOnShowing(e -> {
            boolean none = selected().isEmpty();
            open.setDisable(none || location(selected().get()) == null);
            copy.setDisable(none);
            uninstall.setDisable(none);
        });
        table.setContextMenu(menu);
    }

    private void load() {
        loaded = true;
        summary.setText("Завантаження...");
        Task<List<InstalledProgram>> task = new Task<>() {
            @Override
            protected List<InstalledProgram> call() {
                return service.list();
            }
        };
        task.setOnSucceeded(e -> {
            rows.setAll(task.getValue().stream().map(this::toRow).toList());
            table.setPlaceholder(new Label("Нічого не знайдено"));
            updateSummary();
        });
        task.setOnFailed(e -> {
            log.error("Cannot read installed programs", task.getException());
            summary.setText("Не вдалося прочитати список програм");
            table.setPlaceholder(new Label("Не вдалося прочитати список програм"));
        });
        Thread.ofVirtual().name("programs").start(task);
    }

    private Row toRow(InstalledProgram p) {
        if (p.size() > 0) {
            return new Row(p, p.size(), false);
        }
        Path location = location(new Row(p, 0, false));
        OptionalLong fromScan = location != null ? scannedSize.apply(location) : OptionalLong.empty();
        return fromScan.isPresent()
                ? new Row(p, fromScan.getAsLong(), true)
                : new Row(p, 0, false);
    }

    private void applyFilter(String text) {
        String q = text == null ? "" : text.strip().toLowerCase(Locale.ROOT);
        filtered.setPredicate(q.isEmpty() ? null : r ->
                r.program().name().toLowerCase(Locale.ROOT).contains(q)
                        || r.program().publisher().toLowerCase(Locale.ROOT).contains(q));
        updateSummary();
    }

    private void updateSummary() {
        long total = filtered.stream().mapToLong(Row::size).sum();
        summary.setText(filtered.size() + " з " + rows.size() + " програм" + (total > 0 ? ", " + Format.size(total) : ""));
    }

    private void uninstallSelected() {
        Optional<Row> row = selected();
        if (row.isEmpty()) {
            return;
        }
        InstalledProgram p = row.get().program();
        ButtonType ok = new ButtonType("Видалити", ButtonBar.ButtonData.OK_DONE);
        ButtonType cancel = new ButtonType("Скасувати", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, "", ok, cancel);
        alert.initOwner(getScene().getWindow());
        alert.setTitle("Видалення програми");
        alert.setHeaderText("Видалити " + p.name() + "?");
        Label details = new Label("Буде запущено деінсталятор програми:\n" + p.uninstallString());
        details.setWrapText(true);
        alert.getDialogPane().setContent(details);
        alert.getDialogPane().setPrefWidth(560);
        ((Button) alert.getDialogPane().lookupButton(ok)).setDefaultButton(false);
        ((Button) alert.getDialogPane().lookupButton(cancel)).setDefaultButton(true);
        if (alert.showAndWait().filter(b -> b == ok).isEmpty()) {
            return;
        }
        try {
            Optional<Process> process = service.uninstall(p);
            summary.setText("Запущено деінсталятор " + p.name());
            // Many uninstallers copy themselves to %TEMP% and exit at once, so this
            // refresh can come too early; the "Оновити" button covers that case.
            process.ifPresent(pr -> pr.onExit().thenRun(() -> Platform.runLater(this::load)));
        } catch (Exception e) {
            log.warn("Cannot start uninstaller for {}", p.name(), e);
            summary.setText("Не вдалося запустити деінсталятор: " + e.getMessage());
        }
    }

    private void openLocation(Row row) {
        Path path = location(row);
        if (path != null) {
            WinUtil.showInExplorer(path, false);
        }
    }

    private static Path location(Row row) {
        String value = row.program().installLocation();
        if (value.isBlank()) {
            return null;
        }
        try {
            Path path = Path.of(value);
            return path.isAbsolute() && Files.isDirectory(path) ? path : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private Optional<Row> selected() {
        return Optional.ofNullable(table.getSelectionModel().getSelectedItem());
    }

    private static TableColumn<Row, String> text(String title, Function<Row, String> value) {
        TableColumn<Row, String> col = new TableColumn<>(title);
        col.setCellValueFactory(c -> new ReadOnlyObjectWrapper<>(value.apply(c.getValue())));
        return col;
    }
}
