package com.diskanalyzer.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

final class Links {

    private static final Logger log = LoggerFactory.getLogger(Links.class);

    private Links() {
    }

    /**
     * Junctions are reported as "other" directories. OneDrive placeholders are too,
     * but they resolve to themselves.
     */
    static boolean isLink(Path dir, BasicFileAttributes attrs) {
        if (attrs.isSymbolicLink()) {
            return true;
        }
        if (!attrs.isOther()) {
            return false;
        }
        try {
            Path real = dir.toRealPath();
            return !real.toString().equalsIgnoreCase(dir.toAbsolutePath().toString());
        } catch (IOException e) {
            log.debug("Cannot resolve {}: {}", dir, e.toString());
            return true;
        }
    }
}
