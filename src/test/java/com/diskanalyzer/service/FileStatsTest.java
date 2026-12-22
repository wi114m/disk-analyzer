package com.diskanalyzer.service;

import com.diskanalyzer.model.FileCategory;
import com.diskanalyzer.model.FileNode;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FileStatsTest {

    private FileNode sampleTree() {
        FileNode root = FileNode.root(Path.of("C:\\data"), 0);
        FileNode movies = root.addDirectory("movies", 0);
        movies.addFile("a.mkv", 5000, 0);
        movies.addFile("b.MP4", 3000, 0);
        movies.addAggregate(40, 4, 0);
        FileNode stuff = root.addDirectory("stuff", 0);
        stuff.addFile("win.iso", 4000, 0);
        stuff.addFile("setup.exe", 2000, 0);
        stuff.addFile("README", 1000, 0);
        stuff.addFile("data.weird", 1500, 0);
        return root;
    }

    @Test
    void topFilesAreLargestFirstAndSkipAggregates() {
        List<FileNode> top = FileStats.topFiles(sampleTree(), 3);

        assertEquals(List.of("a.mkv", "win.iso", "b.MP4"), top.stream().map(FileNode::getName).toList());
    }

    @Test
    void groupsByCategory() {
        Map<FileCategory, FileStats.Group> groups = FileStats.byCategory(sampleTree()).stream()
                .collect(Collectors.toMap(FileStats.Group::category, g -> g));

        assertEquals(8000, groups.get(FileCategory.VIDEO).size());
        assertEquals(2, groups.get(FileCategory.VIDEO).count());
        assertEquals(4000, groups.get(FileCategory.DISK_IMAGES).size());
        assertEquals(2000, groups.get(FileCategory.INSTALLERS).size());
        assertEquals(2500, groups.get(FileCategory.OTHER).size());
        assertEquals(40, groups.get(FileCategory.SMALL).size());
        assertEquals(4, groups.get(FileCategory.SMALL).count());

        List<FileStats.Extension> other = groups.get(FileCategory.OTHER).extensions();
        assertEquals("weird", other.get(0).name());
        assertEquals("", other.get(1).name());
    }

    @Test
    void groupsAreSortedBySize() {
        List<FileStats.Group> groups = FileStats.byCategory(sampleTree());

        assertEquals(FileCategory.VIDEO, groups.getFirst().category());
        assertEquals(FileCategory.SMALL, groups.getLast().category());
    }

    @Test
    void extensionParsing() {
        assertEquals("mkv", FileCategory.extensionOf("film.MKV"));
        assertEquals("gz", FileCategory.extensionOf("a.tar.gz"));
        assertEquals("", FileCategory.extensionOf(".gitignore"));
        assertEquals("", FileCategory.extensionOf("README"));
        assertEquals("", FileCategory.extensionOf("trailing."));
    }
}
