package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Squarified treemap (Bruls, Huizing, van Wijk). Parents come before their children. */
public class TreemapLayout {

    public static final double HEADER = 16;
    private static final double PADDING = 2;
    private static final int MAX_TILES = 20_000;

    public record Tile(FileNode node, double x, double y, double w, double h, int depth, boolean header) {
        public boolean contains(double px, double py) {
            return px >= x && px < x + w && py >= y && py < y + h;
        }
    }

    private final int maxDepth;
    private final double minSize;

    public TreemapLayout(int maxDepth, double minSize) {
        this.maxDepth = maxDepth;
        this.minSize = minSize;
    }

    public List<Tile> layout(FileNode root, double width, double height) {
        List<Tile> tiles = new ArrayList<>();
        addChildren(root, 0, 0, width, height, 0, tiles);
        return tiles;
    }

    private void addChildren(FileNode dir, double x, double y, double w, double h, int depth, List<Tile> out) {
        List<FileNode> items = dir.getChildren().stream()
                .filter(c -> c.getSize() > 0)
                .sorted(Comparator.comparingLong(FileNode::getSize).reversed())
                .toList();
        if (items.isEmpty() || w < 1 || h < 1) {
            return;
        }
        double total = items.stream().mapToLong(FileNode::getSize).sum();
        double[] areas = new double[items.size()];
        for (int i = 0; i < areas.length; i++) {
            areas[i] = items.get(i).getSize() / total * w * h;
        }
        List<double[]> rects = squarify(areas, x, y, w, h);
        for (int i = 0; i < rects.size() && out.size() < MAX_TILES; i++) {
            double[] r = rects.get(i);
            if (r[2] < minSize || r[3] < minSize) {
                continue;
            }
            FileNode node = items.get(i);
            boolean nested = node.isDirectory() && depth + 1 < maxDepth;
            boolean header = nested && r[2] > 60 && r[3] > HEADER * 2.5;
            out.add(new Tile(node, r[0], r[1], r[2], r[3], depth, header));
            if (nested) {
                double top = header ? HEADER : PADDING;
                addChildren(node, r[0] + PADDING, r[1] + top,
                        r[2] - 2 * PADDING, r[3] - top - PADDING, depth + 1, out);
            }
        }
    }

    /** Areas must be sorted from largest to smallest and add up to w * h. */
    static List<double[]> squarify(double[] areas, double x, double y, double w, double h) {
        List<double[]> result = new ArrayList<>(areas.length);
        int i = 0;
        while (i < areas.length) {
            double side = Math.min(w, h);
            int end = i;
            double rowSum = 0;
            double worst = Double.MAX_VALUE;
            while (end < areas.length) {
                double sum = rowSum + areas[end];
                double next = worstRatio(areas[i], areas[end], sum, side);
                if (end > i && next > worst) {
                    break;
                }
                worst = next;
                rowSum = sum;
                end++;
            }
            double thickness = side > 0 ? rowSum / side : 0;
            if (w >= h) {
                double cy = y;
                for (int k = i; k < end; k++) {
                    double len = thickness > 0 ? areas[k] / thickness : 0;
                    result.add(new double[]{x, cy, thickness, len});
                    cy += len;
                }
                x += thickness;
                w -= thickness;
            } else {
                double cx = x;
                for (int k = i; k < end; k++) {
                    double len = thickness > 0 ? areas[k] / thickness : 0;
                    result.add(new double[]{cx, y, len, thickness});
                    cx += len;
                }
                y += thickness;
                h -= thickness;
            }
            i = end;
        }
        return result;
    }

    private static double worstRatio(double max, double min, double sum, double side) {
        if (sum == 0 || min == 0) {
            return Double.MAX_VALUE;
        }
        double s2 = sum * sum;
        double side2 = side * side;
        return Math.max(side2 * max / s2, s2 / (side2 * min));
    }
}
