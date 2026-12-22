package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.service.TreemapLayout.Tile;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreemapLayoutTest {

    @Test
    void squarifyFillsTheRectangleExactly() {
        double[] areas = {6, 6, 4, 3, 2, 2, 1};
        List<double[]> rects = TreemapLayout.squarify(areas, 0, 0, 6, 4);

        assertEquals(areas.length, rects.size());
        double total = 0;
        for (int i = 0; i < rects.size(); i++) {
            double[] r = rects.get(i);
            assertEquals(areas[i], r[2] * r[3], 1e-9, "area of tile " + i);
            assertTrue(r[0] >= -1e-9 && r[1] >= -1e-9 && r[0] + r[2] <= 6 + 1e-9 && r[1] + r[3] <= 4 + 1e-9);
            total += r[2] * r[3];
        }
        assertEquals(24, total, 1e-9);
    }

    @Test
    void squarifyKeepsTilesCloseToSquare() {
        double[] areas = new double[10];
        java.util.Arrays.fill(areas, 10);
        for (double[] r : TreemapLayout.squarify(areas, 0, 0, 20, 5)) {
            double ratio = Math.max(r[2] / r[3], r[3] / r[2]);
            assertTrue(ratio < 3, "ratio " + ratio);
        }
    }

    @Test
    void tileAreasFollowSizes() {
        FileNode root = FileNode.root(Path.of("C:\\data"), 0);
        root.addFile("big.bin", 300, 0);
        root.addFile("mid.bin", 200, 0);
        root.addFile("small.bin", 100, 0);
        root.addTotals(600, 3);

        List<Tile> tiles = new TreemapLayout(3, 1).layout(root, 600, 100);

        assertEquals(3, tiles.size());
        assertEquals("big.bin", tiles.get(0).node().getName());
        assertEquals(30_000, area(tiles.get(0)), 1e-6);
        assertEquals(20_000, area(tiles.get(1)), 1e-6);
        assertEquals(10_000, area(tiles.get(2)), 1e-6);
    }

    @Test
    void nestsFolderContentsInsideTheFolderTile() {
        FileNode root = FileNode.root(Path.of("C:\\data"), 0);
        FileNode dir = root.addDirectory("dir", 0);
        dir.addFile("a.bin", 500, 0);
        dir.addFile("b.bin", 500, 0);
        dir.addTotals(1000, 2);

        List<Tile> tiles = new TreemapLayout(3, 1).layout(root, 400, 300);

        Tile folder = tiles.getFirst();
        assertEquals(dir, folder.node());
        assertEquals(0, folder.depth());
        assertTrue(folder.header());
        for (Tile t : tiles.subList(1, tiles.size())) {
            assertEquals(1, t.depth());
            assertTrue(t.x() >= folder.x() && t.y() >= folder.y() + TreemapLayout.HEADER - 1e-9);
            assertTrue(t.x() + t.w() <= folder.x() + folder.w() + 1e-9);
            assertTrue(t.y() + t.h() <= folder.y() + folder.h() + 1e-9);
        }
    }

    @Test
    void dropsTilesThatAreTooSmallAndEmptyNodes() {
        FileNode root = FileNode.root(Path.of("C:\\data"), 0);
        root.addFile("huge.bin", 1_000_000, 0);
        root.addFile("tiny.bin", 1, 0);
        root.addFile("empty.bin", 0, 0);
        root.addTotals(1_000_001, 3);

        List<Tile> tiles = new TreemapLayout(3, 4).layout(root, 200, 100);

        assertEquals(1, tiles.size());
        assertEquals("huge.bin", tiles.getFirst().node().getName());
    }

    private static double area(Tile t) {
        return t.w() * t.h();
    }
}
