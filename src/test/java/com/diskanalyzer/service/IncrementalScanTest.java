package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.ScanResult;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import java.util.stream.Stream;

import static com.diskanalyzer.service.ScannerTest.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncrementalScanTest {

    @TempDir
    Path temp;

    private Path dir;
    private final Scanner scanner = new Scanner(1000, 4, false);

    @BeforeEach
    void realPath() throws IOException {
        dir = Files.createDirectory(temp.toRealPath().resolve("root"));
        Assumptions.assumeTrue(ChangeJournal.markOf(dir) != null);
    }

    @Test
    void seesCreatedChangedAndDeletedFiles() throws IOException {
        write(dir.resolve("a/big.bin"), 5000);
        write(dir.resolve("a/tiny.txt"), 10);
        write(dir.resolve("b/c/old.bin"), 3000);
        ScanResult old = scan();

        write(dir.resolve("a/big.bin"), 9000);
        write(dir.resolve("a/new/deep/x.bin"), 4000);
        Files.delete(dir.resolve("b/c/old.bin"));
        Files.delete(dir.resolve("b/c"));

        assertMatchesFullScan(old);
    }

    @Test
    void seesFoldersThatSwappedNames() throws IOException {
        write(dir.resolve("a/x.bin"), 5000);
        write(dir.resolve("b/y.bin"), 7000);
        ScanResult old = scan();

        Files.move(dir.resolve("a"), dir.resolve("t"));
        Files.move(dir.resolve("b"), dir.resolve("a"));
        Files.move(dir.resolve("t"), dir.resolve("b"));

        assertMatchesFullScan(old);
    }

    @Test
    void seesFolderReplacedByAnEmptyOne() throws IOException {
        write(dir.resolve("a/sub/x.bin"), 5000);
        ScanResult old = scan();

        Files.delete(dir.resolve("a/sub/x.bin"));
        Files.delete(dir.resolve("a/sub"));
        Files.delete(dir.resolve("a"));
        Files.createDirectory(dir.resolve("a"));

        assertMatchesFullScan(old);
    }

    @Test
    void randomChangesGiveTheSameTreeAsAFullScan() throws IOException {
        Random random = new Random(42);
        for (int i = 0; i < 60; i++) {
            write(dir.resolve("d" + random.nextInt(5) + "/d" + random.nextInt(5) + "/f" + i), random.nextInt(3000));
        }
        ScanResult result = scan();
        for (int round = 0; round < 15; round++) {
            for (int i = 0; i < 12; i++) {
                change(random, round * 100 + i);
            }
            result = assertMatchesFullScan(result);
        }
    }

    private void change(Random random, int no) throws IOException {
        List<Path> all;
        try (Stream<Path> walk = Files.walk(dir)) {
            all = new ArrayList<>(walk.filter(p -> !p.equals(dir)).sorted().toList());
        }
        Path any = all.isEmpty() ? dir : all.get(random.nextInt(all.size()));
        Path folder = Files.isDirectory(any) ? any : any.getParent();
        switch (random.nextInt(5)) {
            case 0 -> write(folder.resolve("n" + no), random.nextInt(3000));
            case 1 -> write(folder.resolve("new" + no + "/f"), random.nextInt(3000));
            case 2 -> {
                if (Files.isRegularFile(any)) {
                    write(any, random.nextInt(3000));
                }
            }
            case 3 -> {
                if (!any.equals(dir)) {
                    DeleteService.deleteTree(any);
                }
            }
            default -> {
                if (!any.equals(dir)) {
                    Files.move(any, dir.resolve("moved" + no));
                }
            }
        }
    }

    private ScanResult scan() throws IOException {
        return scanner.scan(dir, () -> false, null);
    }

    private ScanResult assertMatchesFullScan(ScanResult old) throws IOException {
        ScanResult updated = new IncrementalScan(scanner).update(old, () -> false).orElseThrow();
        ScanResult full = scan();
        assertEquals(lines(full.root()), lines(updated.root()));
        assertEquals(full.files(), updated.files());
        assertEquals(full.dirs(), updated.dirs());
        assertTrue(updated.mark().usn() > old.mark().usn());
        return updated;
    }

    private static TreeSet<String> lines(FileNode root) {
        TreeSet<String> lines = new TreeSet<>();
        collect(root, "", lines);
        return lines;
    }

    private static void collect(FileNode node, String path, TreeSet<String> out) {
        out.add(path + " " + node.getSize() + " " + node.getFileCount() + " " + node.isDirectory());
        for (FileNode child : node.getChildren()) {
            collect(child, path + "/" + (child.isAggregate() ? "*" : child.getName()), out);
        }
    }
}
