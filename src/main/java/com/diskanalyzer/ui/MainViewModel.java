package com.diskanalyzer.ui;

import com.diskanalyzer.model.DriveInfo;
import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.ScanResult;
import com.diskanalyzer.service.DeleteService;
import com.diskanalyzer.service.DeleteService.Outcome;
import com.diskanalyzer.service.DriveService;
import com.diskanalyzer.service.ScanCache;
import com.diskanalyzer.service.Scanner;
import com.diskanalyzer.util.Format;
import com.diskanalyzer.util.WinUtil;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.concurrent.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class MainViewModel {

    private static final Logger log = LoggerFactory.getLogger(MainViewModel.class);

    private final DriveService driveService = new DriveService();
    private final Scanner scanner;
    private final ScanCache cache;
    private final DeleteService deleteService;
    private final boolean admin = WinUtil.isAdmin();

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "scanner");
        t.setDaemon(true);
        return t;
    });

    private final ObservableList<DriveInfo> drives = FXCollections.observableArrayList();
    private final ObjectProperty<ScanResult> result = new SimpleObjectProperty<>();
    private final BooleanProperty scanning = new SimpleBooleanProperty();
    private final BooleanProperty deleting = new SimpleBooleanProperty();
    private final StringProperty status = new SimpleStringProperty("");

    private ScanTask currentTask;

    public MainViewModel(Scanner scanner, ScanCache cache, DeleteService deleteService) {
        this.scanner = scanner;
        this.cache = cache;
        this.deleteService = deleteService;
    }

    public void refreshDrives() {
        runInBackground(driveService::listDrives, drives::setAll);
    }

    public void loadCache() {
        runInBackground(() -> {
            try {
                return cache.loadLast();
            } catch (Exception e) {
                log.warn("Cannot read scan cache", e);
                return Optional.<ScanResult>empty();
            }
        }, cached -> cached.ifPresent(r -> {
            if (result.get() == null) {
                result.set(r);
                status.set("Попередній результат від " + Format.date(r.startedAt().toEpochMilli()));
            }
        }));
    }

    public void scan(Path root) {
        scan(root, false);
    }

    public void scan(Path root, boolean full) {
        if (scanning.get() || deleting.get()) {
            return;
        }
        ScanTask task = new ScanTask(scanner, full ? null : cache, root);
        task.messageProperty().addListener((obs, old, msg) -> {
            // The last progress message may arrive after the scan was cancelled.
            if (!task.isDone()) {
                status.set(msg);
            }
        });
        task.setOnSucceeded(e -> {
            ScanResult r = task.getValue();
            result.set(r);
            status.set(summary(r));
            scanning.set(false);
            saveCache(r);
            refreshDrives();
        });
        task.setOnCancelled(e -> {
            status.set("Сканування скасовано");
            scanning.set(false);
        });
        task.setOnFailed(e -> {
            log.error("Scan of {} failed", root, task.getException());
            status.set("Не вдалося просканувати " + root + ": " + task.getException().getMessage());
            scanning.set(false);
        });
        currentTask = task;
        scanning.set(true);
        executor.submit(task);
    }

    public DeleteService.Plan planDelete(List<FileNode> nodes, boolean toTrash) {
        return deleteService.plan(nodes, toTrash);
    }

    public void delete(DeleteService.Plan plan, boolean toTrash, Consumer<List<DeleteService.Result>> onDone) {
        if (deleting.get() || scanning.get() || plan.targets().isEmpty()) {
            return;
        }
        Task<List<DeleteService.Result>> task = new Task<>() {
            @Override
            protected List<DeleteService.Result> call() {
                return plan.targets().stream()
                        .map(n -> toTrash ? deleteService.moveToTrash(n) : deleteService.deletePermanently(n))
                        .toList();
            }
        };
        task.setOnSucceeded(e -> {
            List<DeleteService.Result> results = task.getValue();
            status.set(applyDeletion(results, toTrash));
            deleting.set(false);
            if (result.get() != null) {
                saveCache(result.get());
            }
            refreshDrives();
            onDone.accept(results);
        });
        task.setOnFailed(e -> {
            log.error("Delete failed", task.getException());
            status.set("Не вдалося видалити: " + task.getException().getMessage());
            deleting.set(false);
        });
        deleting.set(true);
        status.set(toTrash ? "Переміщення в кошик..." : "Видалення...");
        Thread.ofVirtual().name("delete").start(task);
    }

    private String applyDeletion(List<DeleteService.Result> results, boolean toTrash) {
        long freed = 0;
        int done = 0;
        int failed = 0;
        for (DeleteService.Result r : results) {
            FileNode node = r.node();
            if (r.outcome() == Outcome.FAILED) {
                failed++;
                continue;
            }
            FileNode parent = node.getParent();
            freed += node.getSize();
            node.detach();
            if (r.outcome() == Outcome.PARTIAL) {
                freed -= r.rescanned().getSize();
                parent.attach(r.rescanned());
                failed++;
            } else {
                done++;
            }
        }
        StringBuilder sb = new StringBuilder(toTrash ? "Переміщено в кошик " : "Видалено ")
                .append(done).append(" з ").append(results.size())
                .append(", ").append(Format.size(freed));
        if (failed > 0) {
            sb.append(". Не вдалося видалити ").append(failed).append("");
        }
        return sb.toString();
    }

    public void refreshFolders(List<Path> folders, Runnable onDone) {
        ScanResult r = result.get();
        if (r == null || scanning.get() || deleting.get()) {
            return;
        }
        List<FileNode> nodes = folders.stream()
                .map(p -> r.root().find(p))
                .filter(n -> n != null && n.isDirectory() && !n.isRoot())
                .distinct()
                .toList();
        if (nodes.isEmpty()) {
            return;
        }
        runInBackground(() -> {
            List<FileNode> fresh = new ArrayList<>();
            for (FileNode node : nodes) {
                fresh.add(scanner.scan(node.getPath(), () -> false, null).root());
            }
            return fresh;
        }, fresh -> {
            if (result.get() != r) {
                return;
            }
            for (int i = 0; i < nodes.size(); i++) {
                FileNode parent = nodes.get(i).getParent();
                if (parent != null) {
                    nodes.get(i).detach();
                    parent.attach(fresh.get(i));
                }
            }
            saveCache(r);
            refreshDrives();
            onDone.run();
        });
    }

    public void cancel() {
        if (currentTask != null) {
            currentTask.cancel();
        }
    }

    public void shutdown() {
        cancel();
        executor.shutdownNow();
    }

    private String summary(ScanResult r) {
        StringBuilder sb = new StringBuilder("Готово: ")
                .append(Format.files(r.files())).append(", ")
                .append(Format.size(r.root().getSize()))
                .append(" за ").append(Math.max(1, r.time().toSeconds())).append(" с");
        if (r.skipped() > 0) {
            sb.append(". Немає доступу до ").append(Format.count(r.skipped(), "елемента", "елементів", "елементів"));
            if (!admin) {
                sb.append(", запустіть від імені адміністратора, щоб побачити все");
            }
        }
        return sb.toString();
    }

    private void saveCache(ScanResult r) {
        Thread.ofVirtual().name("cache-writer").start(() -> {
            try {
                cache.save(r);
            } catch (Exception e) {
                log.warn("Cannot save scan cache", e);
            }
        });
    }

    private <T> void runInBackground(Callable<T> work, Consumer<T> onDone) {
        Task<T> task = new Task<>() {
            @Override
            protected T call() throws Exception {
                return work.call();
            }
        };
        task.setOnSucceeded(e -> onDone.accept(task.getValue()));
        task.setOnFailed(e -> log.warn("Background task failed", task.getException()));
        Thread.ofVirtual().start(task);
    }

    public ObservableList<DriveInfo> getDrives() {
        return drives;
    }

    public ReadOnlyObjectProperty<ScanResult> resultProperty() {
        return result;
    }

    public ReadOnlyBooleanProperty scanningProperty() {
        return scanning;
    }

    public ReadOnlyBooleanProperty deletingProperty() {
        return deleting;
    }

    public ReadOnlyStringProperty statusProperty() {
        return status;
    }

    public boolean isAdmin() {
        return admin;
    }
}
