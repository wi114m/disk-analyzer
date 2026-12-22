package com.diskanalyzer.ui;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import com.diskanalyzer.service.DeleteService;
import com.diskanalyzer.service.ProtectedPaths;
import com.diskanalyzer.service.ScanCache;
import com.diskanalyzer.service.Scanner;
import com.diskanalyzer.util.AppPaths;
import javafx.application.Application;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Objects;
import java.util.prefs.Preferences;

public class DiskAnalyzerApp extends Application {

    private static final Logger log = LoggerFactory.getLogger(DiskAnalyzerApp.class);
    private static final String DARK_KEY = "darkTheme";

    private final Preferences prefs = Preferences.userNodeForPackage(DiskAnalyzerApp.class);
    private MainViewModel model;

    @Override
    public void start(Stage stage) throws IOException {
        boolean dark = prefs.getBoolean(DARK_KEY, false);
        applyTheme(dark);

        Scanner scanner = new Scanner();
        DeleteService deleteService = new DeleteService(loadProtectedPaths(), scanner);
        model = new MainViewModel(scanner, new ScanCache(AppPaths.dataDir()), deleteService);
        MainView view = new MainView(model, dark, on -> {
            applyTheme(on);
            prefs.putBoolean(DARK_KEY, on);
        });

        Scene scene = new Scene(view, 1200, 760);
        scene.getStylesheets().add(Objects.requireNonNull(
                getClass().getResource("/css/app.css")).toExternalForm());
        stage.setScene(scene);
        stage.setTitle("Disk Analyzer");
        stage.getIcons().setAll(AppIcon.images());
        stage.setMinWidth(800);
        stage.setMinHeight(500);
        stage.show();

        model.refreshDrives();
        model.loadCache();
    }

    @Override
    public void stop() {
        if (model != null) {
            model.shutdown();
        }
    }

    private static ProtectedPaths loadProtectedPaths() throws IOException {
        try {
            return ProtectedPaths.load(AppPaths.protectedPaths());
        } catch (IOException e) {
            log.warn("Cannot read {}, using built-in list", AppPaths.protectedPaths(), e);
            return ProtectedPaths.defaults();
        }
    }

    private static void applyTheme(boolean dark) {
        setUserAgentStylesheet(dark
                ? new PrimerDark().getUserAgentStylesheet()
                : new PrimerLight().getUserAgentStylesheet());
    }
}
