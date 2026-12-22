package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.ScanResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScanCacheTest {

    @TempDir
    Path dir;

    @Test
    void restoresTreeAfterSave() throws IOException {
        Path data = dir.resolve("data");
        ScannerTest.write(data.resolve("big.bin"), 5000);
        ScannerTest.write(data.resolve("sub/other.bin"), 2000);
        ScannerTest.write(data.resolve("sub/tiny.txt"), 10);
        ScannerTest.write(data.resolve("tiny2.txt"), 20);
        Files.createDirectories(data.resolve("empty"));

        ScanResult original = new Scanner(1000).scan(data, () -> false, null);
        ScanCache cache = new ScanCache(dir.resolve("cache"));
        cache.save(original);
        ScanResult restored = cache.load(data).orElseThrow();

        assertEquals(original.files(), restored.files());
        assertEquals(original.dirs(), restored.dirs());
        assertEquals(original.startedAt().toEpochMilli(), restored.startedAt().toEpochMilli());
        assertEquals(original.mark(), restored.mark());
        assertSameTree(original.root(), restored.root());
        assertSameTree(original.root(), cache.loadLast().orElseThrow().root());
        assertTrue(cache.load(dir).isEmpty());
    }

    @Test
    void missingFileGivesEmptyResult() throws IOException {
        assertTrue(new ScanCache(dir.resolve("none")).loadLast().isEmpty());
    }

    static void assertSameTree(FileNode expected, FileNode actual) {
        assertEquals(expected.getName(), actual.getName());
        assertEquals(expected.getPath(), actual.getPath());
        assertEquals(expected.isDirectory(), actual.isDirectory());
        assertEquals(expected.isAggregate(), actual.isAggregate());
        assertEquals(expected.getSize(), actual.getSize(), () -> "size of " + expected.getPath());
        assertEquals(expected.getFileCount(), actual.getFileCount());
        assertEquals(expected.getLastModified(), actual.getLastModified());
        assertEquals(expected.getChildren().size(), actual.getChildren().size());
        for (int i = 0; i < expected.getChildren().size(); i++) {
            assertSameTree(expected.getChildren().get(i), actual.getChildren().get(i));
        }
    }
}
