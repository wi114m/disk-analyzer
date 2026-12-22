package com.diskanalyzer.ui;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.service.TreemapLayout;
import com.diskanalyzer.service.TreemapLayout.Tile;
import com.diskanalyzer.util.Format;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.VPos;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;

import java.util.List;

/** Hover outline has its own canvas, so moving the mouse does not repaint the tiles. */
class TreemapView extends Region {

    private static final Color[] PALETTE = {
            Color.web("#4e79a7"), Color.web("#f28e2b"), Color.web("#59a14f"), Color.web("#e15759"),
            Color.web("#76b7b2"), Color.web("#edc948"), Color.web("#b07aa1"), Color.web("#ff9da7"),
            Color.web("#9c755f"), Color.web("#86bcb6"), Color.web("#d37295"), Color.web("#a0cbe8"),
    };
    private static final Color SMALL_FILES = Color.web("#8a8f98");
    private static final Color BORDER = Color.rgb(0, 0, 0, 0.35);
    private static final int DEPTH = 3;
    private static final Font LABEL = Font.font("Segoe UI", 11);
    private static final Font HEADER = Font.font("Segoe UI", FontWeight.BOLD, 11);

    private final Canvas tilesCanvas = new Canvas();
    private final Canvas overlay = new Canvas();

    private final TreemapLayout layout = new TreemapLayout(DEPTH, 4);
    private final ObjectProperty<FileNode> current = new SimpleObjectProperty<>();
    private final ObjectProperty<FileNode> hovered = new SimpleObjectProperty<>();

    private FileNode scanRoot;
    private List<Tile> tiles = List.of();
    private double drawnWidth;
    private double drawnHeight;

    TreemapView() {
        getChildren().addAll(tilesCanvas, overlay);
        overlay.setMouseTransparent(true);
        getStyleClass().add("treemap");
        setMinSize(100, 100);

        setOnMouseMoved(this::onMouseMoved);
        setOnMouseExited(e -> {
            hovered.set(null);
            clearOverlay();
        });
        setOnMouseClicked(e -> {
            if (e.getButton() != MouseButton.PRIMARY) {
                return;
            }
            FileNode dir = directoryAt(e.getX(), e.getY());
            if (dir != null) {
                current.set(dir);
                redraw();
            }
        });
    }

    void setScanRoot(FileNode root) {
        scanRoot = root;
        current.set(root);
        redraw();
    }

    void up() {
        FileNode node = current.get();
        if (node != null && node.getParent() != null && node != scanRoot) {
            current.set(node.getParent());
            redraw();
        }
    }

    void goToRoot() {
        current.set(scanRoot);
        redraw();
    }

    void refresh() {
        FileNode node = current.get();
        if (node != null && !isUnder(node, scanRoot)) {
            current.set(scanRoot);
        }
        redraw();
    }

    FileNode nodeAt(double x, double y) {
        Tile tile = tileAt(x, y);
        return tile == null ? null : tile.node();
    }

    ReadOnlyObjectProperty<FileNode> currentProperty() {
        return current;
    }

    ReadOnlyObjectProperty<FileNode> hoveredProperty() {
        return hovered;
    }

    @Override
    protected void layoutChildren() {
        double w = Math.floor(getWidth());
        double h = Math.floor(getHeight());
        if (w != drawnWidth || h != drawnHeight) {
            tilesCanvas.setWidth(w);
            tilesCanvas.setHeight(h);
            overlay.setWidth(w);
            overlay.setHeight(h);
            redraw();
        }
    }

    private void redraw() {
        drawnWidth = tilesCanvas.getWidth();
        drawnHeight = tilesCanvas.getHeight();
        GraphicsContext g = tilesCanvas.getGraphicsContext2D();
        g.clearRect(0, 0, drawnWidth, drawnHeight);
        clearOverlay();
        hovered.set(null);
        FileNode node = current.get();
        if (node == null || drawnWidth < 1 || drawnHeight < 1) {
            tiles = List.of();
            return;
        }
        tiles = layout.layout(node, drawnWidth, drawnHeight);

        // Each top-level tile gets its own color; tiles come parents first, so everything
        // until the next top-level tile belongs to the same branch.
        Color branchColor = PALETTE[0];
        int branch = 0;
        for (Tile t : tiles) {
            if (t.depth() == 0) {
                branchColor = PALETTE[branch++ % PALETTE.length];
            }
            Color base = t.node().isAggregate() ? SMALL_FILES : shade(branchColor, t.depth());
            drawTile(g, t, base);
        }
    }

    private void drawTile(GraphicsContext g, Tile t, Color base) {
        g.setFill(t.node().isDirectory() ? base.darker() : base);
        g.fillRect(t.x(), t.y(), t.w(), t.h());
        g.setStroke(BORDER);
        g.setLineWidth(1);
        g.strokeRect(t.x() + 0.5, t.y() + 0.5, t.w() - 1, t.h() - 1);

        Color text = base.getBrightness() > 0.75 && base.getSaturation() < 0.5 ? Color.BLACK : Color.WHITE;
        g.setFill(text);
        g.setTextAlign(TextAlignment.LEFT);
        g.setTextBaseline(VPos.TOP);
        if (t.header()) {
            g.setFont(HEADER);
            g.fillText(fit(FileTable.displayName(t.node()) + "  " + Format.size(t.node().getSize()), t.w() - 6),
                    t.x() + 4, t.y() + 2);
        } else if (!t.node().isDirectory() || t.depth() == DEPTH - 1) {
            if (t.w() > 40 && t.h() > 16) {
                g.setFont(LABEL);
                g.fillText(fit(FileTable.displayName(t.node()), t.w() - 6), t.x() + 3, t.y() + 2);
                if (t.h() > 32) {
                    g.fillText(fit(Format.size(t.node().getSize()), t.w() - 6), t.x() + 3, t.y() + 16);
                }
            }
        }
    }

    private void onMouseMoved(MouseEvent e) {
        clearOverlay();
        Tile tile = tileAt(e.getX(), e.getY());
        hovered.set(tile != null ? tile.node() : null);
        if (tile != null) {
            GraphicsContext g = overlay.getGraphicsContext2D();
            g.setStroke(Color.WHITE);
            g.setLineWidth(2);
            g.strokeRect(tile.x() + 1, tile.y() + 1, tile.w() - 2, tile.h() - 2);
        }
    }

    private Tile tileAt(double x, double y) {
        for (int i = tiles.size() - 1; i >= 0; i--) {
            if (tiles.get(i).contains(x, y)) {
                return tiles.get(i);
            }
        }
        return null;
    }

    private FileNode directoryAt(double x, double y) {
        FileNode node = nodeAt(x, y);
        while (node != null && !node.isDirectory()) {
            node = node.getParent();
        }
        return node == current.get() ? null : node;
    }

    private void clearOverlay() {
        overlay.getGraphicsContext2D().clearRect(0, 0, overlay.getWidth(), overlay.getHeight());
    }

    private static Color shade(Color base, int depth) {
        return base.deriveColor(0, 1 - 0.15 * depth, 1 + 0.12 * depth, 1);
    }

    // Rough cut to the available width; exact text measuring per tile is too slow.
    private static String fit(String text, double width) {
        int max = (int) (width / 6.2);
        if (max <= 1) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, Math.max(1, max - 3)) + "...";
    }

    private static boolean isUnder(FileNode node, FileNode root) {
        for (FileNode n = node; n != null; n = n.getParent()) {
            if (n == root) {
                return true;
            }
        }
        return false;
    }
}
