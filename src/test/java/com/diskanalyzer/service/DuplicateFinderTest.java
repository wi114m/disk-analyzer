package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DuplicateFinderTest {

    @TempDir
    Path dir;

    private final DuplicateFinder finder = new DuplicateFinder();

    private static byte[] content(int size, long seed) {
        byte[] data = new byte[size];
        new Random(seed).nextBytes(data);
        return data;
    }

    private void write(String name, byte[] data) throws IOException {
        Path file = dir.resolve(name);
        Files.createDirectories(file.getParent());
        Files.write(file, data);
    }

    private FileNode scan() throws IOException {
        return new Scanner(1000).scan(dir, () -> false, null).root();
    }

    private static List<String> names(DuplicateFinder.Group group) {
        return group.files().stream().map(FileNode::getName).sorted().toList();
    }

    @Test
    void findsCopiesInDifferentFolders() throws IOException {
        byte[] video = content(300_000, 1);
        write("a/movie.mp4", video);
        write("b/movie (1).mp4", video);
        write("c/other.mp4", video);
        write("unique.bin", content(300_000, 2));

        List<DuplicateFinder.Group> groups = finder.find(scan(), 1000, () -> false, null);

        assertEquals(1, groups.size());
        assertEquals(List.of("movie (1).mp4", "movie.mp4", "other.mp4"), names(groups.getFirst()));
        assertEquals(600_000, groups.getFirst().wasted());
    }

    @Test
    void sameStartAndEndButDifferentMiddleIsNotADuplicate() throws IOException {
        byte[] first = content(400_000, 3);
        byte[] second = first.clone();
        second[200_000] ^= 1;
        write("first.bin", first);
        write("second.bin", second);

        assertTrue(finder.find(scan(), 1000, () -> false, null).isEmpty());
    }

    @Test
    void smallFilesAreComparedByTheirSampleOnly() throws IOException {
        byte[] data = content(5_000, 4);
        write("x.txt", data);
        write("y.txt", data);
        write("z.txt", content(5_000, 5));

        List<DuplicateFinder.Group> groups = finder.find(scan(), 1000, () -> false, null);

        assertEquals(1, groups.size());
        assertEquals(List.of("x.txt", "y.txt"), names(groups.getFirst()));
    }

    @Test
    void groupsAreSortedByWastedSpaceAndRespectMinSize() throws IOException {
        byte[] small = content(2_000, 6);
        byte[] big = content(200_000, 7);
        write("s1", small);
        write("s2", small);
        write("b1", big);
        write("b2", big);

        FileNode root = scan();
        List<DuplicateFinder.Group> all = finder.find(root, 1000, () -> false, null);
        assertEquals(2, all.size());
        assertEquals(200_000, all.getFirst().size());

        assertEquals(1, finder.find(root, 10_000, () -> false, null).size());
    }

    @Test
    void fileChangedSinceTheScanIsSkipped() throws IOException {
        byte[] data = content(10_000, 8);
        write("p", data);
        write("q", data);
        FileNode root = scan();
        Files.write(dir.resolve("q"), content(20_000, 9));

        assertTrue(finder.find(root, 1000, () -> false, null).isEmpty());
    }

    @Test
    void hardLinksAreNotDuplicates() throws IOException {
        byte[] data = content(50_000, 11);
        write("original.bin", data);
        Files.createLink(dir.resolve("link.bin"), dir.resolve("original.bin"));
        write("copy.bin", data);

        List<DuplicateFinder.Group> groups = finder.find(scan(), 1000, () -> false, null);

        assertEquals(1, groups.size());
        assertEquals(2, groups.getFirst().files().size());
        assertTrue(names(groups.getFirst()).contains("copy.bin"));
    }

    @Test
    void canBeCancelled() throws IOException {
        byte[] data = content(10_000, 10);
        write("p", data);
        write("q", data);

        assertThrows(CancellationException.class, () -> finder.find(scan(), 1000, () -> true, null));
    }
}
