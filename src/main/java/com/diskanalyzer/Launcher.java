package com.diskanalyzer;

import com.diskanalyzer.ui.DiskAnalyzerApp;
import javafx.application.Application;

// Separate entry point so the app starts from a plain classpath jar
// without the JavaFX launcher complaining about missing modules.
public class Launcher {

    public static void main(String[] args) {
        Application.launch(DiskAnalyzerApp.class, args);
    }
}
