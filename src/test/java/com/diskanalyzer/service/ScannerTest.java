package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.ScanResult;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScannerTest {

    @TempDir
    Path dir;

    private final Scanner scanner = new Scanner(1000);

    @Test
    void sumsSizesOfNestedFiles() throws IOException {
        write(dir.resolve("a.bin"), 5000);
        write(dir.resolve("sub/b.bin"), 3000);
        write(dir.resolve("sub/deep/c.bin"), 2000);

        ScanResult result = scan(dir);

        FileNode root = result.root();
        assertEquals(10_000, root.getSize());
        assertEquals(3, root.getFileCount());
        assertEquals(3, result.files());
        assertEquals(2, result.dirs());

        FileNode sub = child(root, "sub");
        assertEquals(5000, sub.getSize());
        assertEquals(2, sub.getFileCount());
        assertEquals(2000, child(sub, "deep").getSize());
    }

    @Test
    void groupsSmallFilesIntoOneNode() throws IOException {
        write(dir.resolve("big.bin"), 4000);
        for (int i = 0; i < 10; i++) {
            write(dir.resolve("small" + i + ".txt"), 100);
        }

        FileNode root = scan(dir).root();

        assertEquals(2, root.getChildren().size());
        FileNode aggregate = root.getChildren().stream().filter(FileNode::isAggregate).findFirst().orElseThrow();
        assertEquals(1000, aggregate.getSize());
        assertEquals(10, aggregate.getFileCount());
        assertEquals(dir.toAbsolutePath(), aggregate.getPath());
        assertEquals(5000, root.getSize());
        assertEquals(11, root.getFileCount());
    }

    @Test
    void emptyDirectoryHasZeroSize() throws IOException {
        Files.createDirectories(dir.resolve("empty"));

        FileNode root = scan(dir).root();

        FileNode empty = child(root, "empty");
        assertTrue(empty.isDirectory());
        assertEquals(0, empty.getSize());
        assertFalse(empty.hasChildren());
    }

    @Test
    void buildsPathsFromParents() throws IOException {
        Path file = dir.resolve("x/y/z.bin");
        write(file, 2000);

        FileNode root = scan(dir).root();

        FileNode z = child(child(child(root, "x"), "y"), "z.bin");
        assertEquals(file.toAbsolutePath(), z.getPath());
    }

    @Test
    void stopsWhenCancelled() throws IOException {
        write(dir.resolve("a/1.bin"), 2000);
        write(dir.resolve("b/2.bin"), 2000);

        ScanResult result = scanner.scan(dir, () -> true, null);

        assertTrue(result.cancelled());
        assertEquals(0, result.files());
    }

    @Test
    void doesNotEnterJunctions() throws Exception {
        write(dir.resolve("real/data.bin"), 3000);
        Path junction = dir.resolve("link");
        Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                junction.toString(), dir.resolve("real").toString())
                .redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        Assumptions.assumeTrue(p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0,
                "mklink /J is not available");

        FileNode root = scan(dir).root();

        assertEquals(3000, root.getSize());
        assertEquals(1, root.getFileCount());
        assertNull(find(root, "link"));
    }

    @Test
    void doesNotFollowSymlinks() throws IOException {
        write(dir.resolve("real/data.bin"), 3000);
        try {
            Files.createSymbolicLink(dir.resolve("link"), dir.resolve("real"));
            Files.createSymbolicLink(dir.resolve("file-link.bin"), dir.resolve("real/data.bin"));
        } catch (IOException | UnsupportedOperationException e) {
            Assumptions.abort("Symlinks need admin rights or developer mode");
        }

        FileNode root = scan(dir).root();

        assertEquals(3000, root.getSize());
        assertEquals(1, root.getFileCount());
    }

    @Test
    void scanningAFileGivesItsSize() throws IOException {
        Path file = dir.resolve("single.bin");
        write(file, 2500);

        FileNode root = scan(file).root();

        assertEquals(2500, root.getSize());
        assertNotNull(find(root, "single.bin"));
    }

    @Test
    void parallelScanBuildsTheSameTree() throws IOException {
        for (int a = 0; a < 6; a++) {
            for (int b = 0; b < 5; b++) {
                for (int c = 0; c < 4; c++) {
                    write(dir.resolve("a" + a + "/b" + b + "/f" + c + ".bin"), 500 * (a + b + c + 1));
                }
                write(dir.resolve("a" + a + "/b" + b + "/deep/x/y/big.bin"), 3000);
            }
        }

        FileNode single = new Scanner(1000, 1).scan(dir, () -> false, null).root();
        FileNode parallel = new Scanner(1000, 16).scan(dir, () -> false, null).root();

        assertEquals(describe(single), describe(parallel));
        assertEquals(single.getSize(), parallel.getSize());
        assertEquals(single.getFileCount(), parallel.getFileCount());
    }

    private static String describe(FileNode node) {
        StringBuilder sb = new StringBuilder();
        sb.append(node.isAggregate() ? "*" : node.getName()).append(':')
                .append(node.getSize()).append(':').append(node.getFileCount());
        node.getChildren().stream().map(ScannerTest::describe).sorted()
                .forEach(c -> sb.append('[').append(c).append(']'));
        return sb.toString();
    }

    @Test
    void findsNodesByPathIgnoringCase() throws IOException {
        write(dir.resolve("Apps/Tool/bin/tool.bin"), 2000);
        write(dir.resolve("Apps/Tool/readme.txt"), 10);

        FileNode root = scan(dir).root();

        FileNode tool = root.find(dir.resolve("apps/TOOL"));
        assertNotNull(tool);
        assertEquals(2010, tool.getSize());
        assertEquals(root, root.find(dir));
        assertNotNull(root.find(dir.resolve("Apps/Tool/bin/tool.bin")));
        assertNull(root.find(dir.resolve("Apps/Missing")));
        assertNull(root.find(dir.resolveSibling(dir.getFileName() + "x")));
    }

    private ScanResult scan(Path path) throws IOException {
        return scanner.scan(path, () -> false, null);
    }

    static void write(Path file, int size) throws IOException {
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[size]);
    }

    static FileNode child(FileNode parent, String name) {
        FileNode node = find(parent, name);
        assertNotNull(node, "no child " + name);
        return node;
    }

    private static FileNode find(FileNode parent, String name) {
        return parent.getChildren().stream()
                .filter(c -> name.equals(c.getName()))
                .findFirst()
                .orElse(null);
    }
}
