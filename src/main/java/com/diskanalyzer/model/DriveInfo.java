package com.diskanalyzer.model;

import java.nio.file.Path;

public record DriveInfo(Path root, String label, String type, long total, long free) {

    public long used() {
        return total - free;
    }

    public double usedRatio() {
        return total == 0 ? 0 : (double) used() / total;
    }

    public String displayName() {
        String letter = root.toString().replace("\\", "");
        return label == null || label.isBlank() ? letter : label + " (" + letter + ")";
    }
}
