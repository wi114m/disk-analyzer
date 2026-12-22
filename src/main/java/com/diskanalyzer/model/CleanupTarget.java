package com.diskanalyzer.model;

import java.nio.file.Path;
import java.util.List;

public record CleanupTarget(String title, String description, Kind kind, List<Path> paths,
                            boolean toTrash, boolean selectedByDefault) {

    public enum Kind { FOLDERS, RECYCLE_BIN }

    public boolean isOn(Path drive) {
        return kind == Kind.RECYCLE_BIN || paths.stream().anyMatch(p -> drive.equals(p.getRoot()));
    }
}
