package io.github.clonnix.terrasketch.core.ui;

import io.github.clonnix.terrasketch.core.sketch.LineRule;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
import io.github.clonnix.terrasketch.core.sketch.StrokeLine;
import io.github.clonnix.terrasketch.core.sketch.Strictness;
import io.github.clonnix.terrasketch.core.ui.Painter.Weight;
import io.github.clonnix.terrasketch.core.view.Frame;
import io.github.clonnix.terrasketch.core.view.MapView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

/**
 * The whole screen, apart from the map and the 3D view behind it. It does not know the game, so it can be tested without
 * it. Everything is measured in units: at full HD one unit is one pixel, and larger screens make them larger.
 */
public final class TerraSketchUi {
    public static final int LEFT = 0;
    public static final int RIGHT = 1;
    private static final double EDGE = 24.0;
    private static final double RAIL = 100.0;
    private static final double SIDE = 400.0;
    private static final double INNER = SIDE - 40.0;
    private static final double GRAPH = 268.0;
    private static final double SMALLEST_SCALE = 0.6;
    private static final int WIDEST = 8000;
    private static final StrokeKind[] TOOLS = {null, StrokeKind.MOUNTAINS, StrokeKind.HILLS, StrokeKind.RIVER, StrokeKind.CANYON,
            StrokeKind.SEA, StrokeKind.LAND, StrokeKind.BIOME, StrokeKind.STRUCTURE};

    private final Host host;
    private final SketchEditor editor;
    private Painter panels;
    private Painter overlay;
    private double scale = 1.0;
    private double width;
    private double height;
    private boolean panelsChanged = true;
    private boolean overlayChanged = true;

    private MapView view = new MapView(0.0, 0.0, 5.0);
    private boolean flying;
    private double[] camera;
    private String info = "";
    private String notice = "";

    private boolean waiting;
    private Progress progress;
    private Result result;
    private long shownSeed;

    private final List<Hit> hits = new ArrayList<>();
    private Object hovered;
    private Hit held;
    private double mouseX;
    private double mouseY;
    private boolean drawing;
    private boolean panning;
    private boolean moved;

    private double scroll;
    private double scrollEnd;
    /** The top and bottom of what scrolls in the panel on the right. */
    private double[] scrollArea = {0.0, 0.0};

    /** The field that is typed in: the seed, or the search in the list of choices. */
    private Object field;
    private String typed = "";
    private boolean choosing;
    private double choiceScroll;

    public TerraSketchUi(Host host, Sketch sketch) {
        this.host = host;
        this.editor = new SketchEditor(sketch);
    }

    public SketchEditor editor() {
        return this.editor;
    }

    public void resize(int pixelWidth, int pixelHeight) {
        if (this.panels != null && this.panels.width() == pixelWidth && this.panels.height() == pixelHeight) {
            return;
        }

        this.close();
        this.scale = Math.max(SMALLEST_SCALE, Math.min(pixelWidth / 1500.0, pixelHeight / 1000.0) * 0.97);

        if (this.scale > 0.9 && this.scale < 1.12) {
            // Letters are sharpest without scaling.
            this.scale = 1.0;
        }

        this.width = pixelWidth / this.scale;
        this.height = pixelHeight / this.scale;
        this.panels = new Painter(pixelWidth, pixelHeight, this.scale);
        this.overlay = new Painter(pixelWidth, pixelHeight, this.scale);
        this.repaint();
    }

    public void close() {
        if (this.panels != null) {
            this.panels.close();
            this.overlay.close();
        }
    }

    public void repaint() {
        this.panelsChanged = true;
        this.overlayChanged = true;
    }

    /** The map as it is shown, in units. */
    public MapView view() {
        return this.view;
    }

    public void setView(MapView view) {
        this.view = view;
        this.overlayChanged = true;
    }

    public double scale() {
        return this.scale;
    }

    public double width() {
        return this.width;
    }

    public double height() {
        return this.height;
    }

    /** Whether the 3D view fills the screen instead of the map. */
    public boolean isFlying() {
        return this.flying;
    }

    public void setFlying(boolean flying) {
        this.flying = flying;
        this.repaint();
    }

    public boolean isTyping() {
        return this.field != null;
    }

    /** Where the small 3D view goes, as x, y, width and height in units, or null when it is not shown. */
    public double[] smallView() {
        return this.result == null || this.flying || this.choosing || this.scroll > 0.0 ? null
                : new double[]{this.width - EDGE - SIDE + 20.0, EDGE + 20.0, INNER, 186.0};
    }

    public void showCamera(double x, double z, double yaw) {
        if (this.camera == null || Math.abs(this.camera[0] - x) + Math.abs(this.camera[1] - z) > this.view.blocksPerPixel() * 0.5 || this.camera[2] != yaw) {
            this.camera = new double[]{x, z, yaw};
            this.overlayChanged = true;
        }
    }

    /** @param notice something that is going on, such as loading, or an empty text */
    public void showInfo(String info, String notice) {
        if (!this.info.equals(info) || !this.notice.equals(notice)) {
            this.info = info;
            this.notice = notice;
            this.panelsChanged = true;
        }
    }

    public void showWaiting() {
        this.result = null;
        this.waiting = true;
        this.progress = null;
        this.panelsChanged = true;
    }

    public void showProgress(Progress progress) {
        this.waiting = false;
        this.result = null;

        if (!progress.equals(this.progress)) {
            this.progress = progress;
            this.panelsChanged = true;
        }
    }

    public void showResult(Result result) {
        this.stopShowingSearch();
        this.result = result;
        this.scroll = 0.0;
        this.editor.choose(null);

        if (this.editor.selectedStroke() == SketchEditor.NONE && !this.editor.sketch().isEmpty()) {
            this.editor.select(0, 0);
        }

        this.repaint();
    }

    public boolean hasResult() {
        return this.result != null;
    }

    /** Also forgets what was found, because it says nothing about another drawing. */
    public void clearResult() {
        if (this.result != null) {
            this.result = null;
            this.repaint();
        }
    }

    public void stopShowingSearch() {
        this.waiting = false;
        this.progress = null;
        this.panelsChanged = true;
    }

    private boolean isSearching() {
        return this.waiting || this.progress != null;
    }

    /** @return the pictures that changed, the drawing first and what goes on top of it second, or null for each that did not */
    public Frame[] paint() {
        if (this.shownSeed != this.host.seed()) {
            this.shownSeed = this.host.seed();
            this.panelsChanged = true;
        }

        Frame[] frames = new Frame[2];

        if (this.overlayChanged) {
            this.overlayChanged = false;
            this.overlay.clear();

            if (!this.flying) {
                this.paintDrawing(this.overlay);
            }

            frames[0] = this.overlay.frame();
        }

        if (this.panelsChanged) {
            this.panelsChanged = false;
            this.panels.clear();
            this.hits.clear();
            this.paintPanels(this.panels);
            frames[1] = this.panels.frame();
        }

        return frames;
    }

    // What is on the map

    private double[] pixel(double x, double z) {
        return new double[]{this.view.pixelX(x, this.width), this.view.pixelY(z, this.height)};
    }

    private void paintDrawing(Painter painter) {
        double zoom = this.view.blocksPerPixel();
        List<Stroke> strokes = this.editor.sketch().strokes();

        for (int i = 0; i < strokes.size(); i++) {
            this.paintWidth(painter, strokes.get(i), i == this.editor.selectedStroke(), zoom);
        }

        List<double[]> labels = new ArrayList<>();

        for (int i = strokes.size() - 1; i >= 0; i--) {
            // The selected one goes on top, so it is drawn last.
            if (i != this.editor.selectedStroke()) {
                this.paintStroke(painter, strokes.get(i), false, zoom, labels);
            }
        }

        if (this.editor.stroke() != null) {
            this.paintStroke(painter, this.editor.stroke(), true, zoom, labels);
        }

        if (this.editor.trail().size() > 1) {
            painter.line(this.editor.trail().stream().map(place -> this.pixel(place[0], place[1])).toArray(double[][]::new), 5.0, Painter.WHITE, false);
        }

        if (this.editor.isExtending() && this.editor.point() != null && !this.drawing && !this.isOverPanel()) {
            double[] from = this.pixel(this.editor.point().x(), this.editor.point().z());
            painter.line(new double[][]{from, {this.mouseX, this.mouseY}}, 3.0, 0xB0FFFFFF, true);
        }

        if (this.camera != null) {
            double[] eye = this.pixel(this.camera[0], this.camera[1]);
            double[] far = {eye[0] + Math.sin(this.camera[2]) * 26.0, eye[1] - Math.cos(this.camera[2]) * 26.0};
            painter.line(new double[][]{eye, far}, 7.0, Painter.DARK, false);
            painter.line(new double[][]{eye, far}, 3.0, Painter.WHITE, false);
            painter.box(eye[0] - 7.0, eye[1] - 7.0, 14.0, 14.0, 4.0, Painter.WHITE);
            painter.box(eye[0] - 4.0, eye[1] - 4.0, 8.0, 8.0, 2.0, Painter.DARK);
        }
    }

    private void paintWidth(Painter painter, Stroke stroke, boolean selected, double zoom) {
        double radius = stroke.shape().width() / 2.0 / zoom;
        int color = color(stroke.kind()) & 0xFFFFFF | (selected ? 0x46000000 : 0x26000000);

        if (stroke.kind() == StrokeKind.STRUCTURE || radius < 3.0) {
            return;
        }

        if (stroke.points().size() == 1) {
            double[] middle = this.pixel(stroke.points().getFirst().x(), stroke.points().getFirst().z());
            painter.circle(middle[0], middle[1], radius * stroke.points().getFirst().widthFactor(), color);
        } else {
            painter.line(this.path(stroke), radius * 2.0, color, false);
        }
    }

    private double[][] path(Stroke stroke) {
        return stroke.points().stream().map(point -> this.pixel(point.x(), point.z())).toArray(double[][]::new);
    }

    private void paintStroke(Painter painter, Stroke stroke, boolean selected, double zoom, List<double[]> labels) {
        int color = selected ? Painter.WHITE : color(stroke.kind());
        double[][] path = this.path(stroke);

        if (path.length > 1) {
            painter.line(path, selected ? 10.0 : 8.0, Painter.DARK, false);
            LineRule rule = stroke.shape().line();
            // A line that only connects the points looks like it.
            painter.line(path, (selected ? 5.0 : 4.0) + (rule.isWhole() ? 2.0 : 0.0), rule == LineRule.STRICT ? Painter.ACCENT : color, !rule.isWhole());
        }

        for (int i = 0; i < path.length; i++) {
            Stroke.Point point = stroke.points().get(i);
            boolean chosen = selected && i == this.editor.selectedPoint();
            double away = point.placeOff() / zoom;

            if (selected && away > 16.0) {
                painter.circle(path[i][0], path[i][1], away, chosen ? 0x22FF7A4D : 0x18FFFFFF);
                painter.ring(path[i][0], path[i][1], away, 3.0, chosen ? Painter.ACCENT : 0xD0FFFFFF, true);
            }
        }

        for (int i = 0; i < path.length; i++) {
            Stroke.Point point = stroke.points().get(i);
            boolean chosen = selected && i == this.editor.selectedPoint();
            double size = chosen ? 15.0 : selected ? 12.0 : 9.0;
            painter.circle(path[i][0], path[i][1], size + 2.5, Painter.DARK);
            painter.circle(path[i][0], path[i][1], size, color);
            painter.circle(path[i][0], path[i][1], size - (selected ? 5.0 : 3.5), chosen ? Painter.ACCENT : Painter.DARK);

            if (selected) {
                String text = (stroke.kind().hasHeights() ? "Y " + point.height() + "  " : "") + this.name(point.strictness());
                double wide = Painter.textWidth(text, 16.0, Weight.BOLD) + 20.0;
                double[] label = {path[i][0] - wide / 2.0, path[i][1] - size - 41.0, wide, 31.0};

                // Points close together would hide each other.
                if (chosen || labels.stream().noneMatch(other -> other[0] < label[0] + label[2] && label[0] < other[0] + other[2]
                        && other[1] < label[1] + label[3] && label[1] < other[1] + other[3])) {
                    labels.add(label);
                    painter.box(label[0], label[1], label[2], label[3], 8.0, chosen ? Painter.ACCENT : Painter.DARK);
                    painter.text(text, label[0] + 10.0, label[1] + 15.5, 16.0, Weight.BOLD, chosen ? Painter.ON_ACCENT : Painter.TEXT);
                }
            }
        }
    }

    private static int color(StrokeKind kind) {
        return switch (kind) {
            case MOUNTAINS -> 0xFFF3F5F1;
            case HILLS -> 0xFFE3C35A;
            case LAND -> 0xFFA6E36E;
            case SEA -> 0xFF4A8CFF;
            case RIVER -> Painter.WATER;
            case CANYON -> 0xFFFF6B5A;
            case BIOME -> 0xFFE58BEA;
            case STRUCTURE -> 0xFFFFD75E;
        };
    }

    // Panels

    private String name(Strictness strictness) {
        return this.host.text("strictness." + strictness.name().toLowerCase(Locale.ROOT));
    }

    private String name(StrokeKind kind) {
        return this.host.text("tool." + (kind == null ? "select" : kind.name().toLowerCase(Locale.ROOT)));
    }

    private static Icons icon(StrokeKind kind) {
        return switch (kind) {
            case null -> Icons.SELECT;
            case MOUNTAINS -> Icons.MOUNTAIN;
            case HILLS -> Icons.HILLS;
            case RIVER -> Icons.RIVER;
            case CANYON -> Icons.CANYON;
            case SEA -> Icons.SEA;
            case LAND -> Icons.LAND;
            case BIOME -> Icons.BIOME;
            case STRUCTURE -> Icons.STRUCTURE;
        };
    }

    private void paintPanels(Painter painter) {
        this.paintTop(painter);

        if (!this.flying) {
            this.paintTools(painter);
        }

        double bottom = this.height - EDGE;

        if (!this.flying && this.showsGraph()) {
            this.paintGraph(painter, this.graphX(), bottom - GRAPH, this.graphWidth());
            bottom -= GRAPH + 12.0;
        }

        double left = this.flying ? EDGE : this.graphX();

        for (String text : new String[]{this.info, this.notice}) {
            if (!text.isEmpty()) {
                double wide = Painter.textWidth(text, 15.0, Weight.MEDIUM) + 28.0;
                painter.box(left, bottom - 34.0, wide, 34.0, 10.0, Painter.PANEL);
                painter.text(text, left + 14.0, bottom - 17.0, 15.0, Weight.MEDIUM, text.equals(this.notice) ? Painter.ACCENT : Painter.TEXT);
                left += wide + 8.0;
            }
        }

        this.paintSide(painter);

        if (this.choosing) {
            this.paintChoices(painter);
        }
    }

    private boolean showsGraph() {
        return this.editor.stroke() != null && this.editor.stroke().kind().hasHeights();
    }

    private double graphX() {
        return EDGE + RAIL + 12.0;
    }

    private double graphWidth() {
        return this.width - this.graphX() - SIDE - EDGE * 2.0;
    }

    private void paintTop(Painter painter) {
        double end = this.width - SIDE - EDGE * 2.0;
        double views = 150.0;
        double viewX = end - views;
        painter.panel(viewX, EDGE, views, 58.0);
        this.choice(painter, "map", viewX + 6.0, EDGE + 6.0, 69.0, 46.0, this.host.text("view.map"), !this.flying, Painter.TEXT, Painter.DARK, () -> this.setFlying(false));
        this.choice(painter, "3d", viewX + 75.0, EDGE + 6.0, 69.0, 46.0, this.host.text("view.world"), this.flying, Painter.TEXT, Painter.DARK, () -> this.setFlying(true));
        double undoX = viewX - 112.0;
        painter.panel(undoX, EDGE, 100.0, 58.0);
        this.iconButton(painter, "undo", Icons.UNDO, undoX + 6.0, EDGE + 6.0, 44.0, 46.0, this.editor.canUndo(), () -> {
            this.editor.undo();
            this.repaint();
        });
        this.iconButton(painter, "redo", Icons.REDO, undoX + 50.0, EDGE + 6.0, 44.0, 46.0, this.editor.canRedo(), () -> {
            this.editor.redo();
            this.repaint();
        });

        double room = undoX - 12.0 - EDGE;
        String customize = this.host.text("button.customize");
        String packs = this.host.text("button.packs");
        double customizeWidth = Painter.textWidth(customize, 15.0, Weight.MEDIUM) + 28.0;
        double packsWidth = Painter.textWidth(packs, 15.0, Weight.MEDIUM) + 28.0;
        boolean titled = room > 640.0;
        double titleWidth = titled ? Painter.textWidth("TerraSketch", 18.0, Weight.BOLD) + 14.0 : 0.0;
        double typeRoom = room - titleWidth - customizeWidth - packsWidth - 118.0;
        String type = Painter.fit(this.host.worldType(), 15.0, Weight.MEDIUM, Math.max(40.0, Math.min(300.0, typeRoom)));
        double typeWidth = Painter.textWidth(type, 15.0, Weight.MEDIUM) + 52.0;
        double x = EDGE + 6.0;
        painter.panel(EDGE, EDGE, titleWidth + typeWidth + customizeWidth + packsWidth + 80.0, 58.0);
        this.iconButton(painter, "back", Icons.BACK, x, EDGE + 6.0, 46.0, 46.0, true, this.host::back);
        x += 52.0;

        if (titled) {
            painter.text("TerraSketch", x, EDGE + 29.0, 18.0, Weight.BOLD, Painter.TEXT);
            x += titleWidth;
        }

        painter.box(x, EDGE + 11.0, typeWidth, 36.0, 9.0, this.isHovered("type") ? Painter.HOVER : Painter.FIELD);
        painter.text(type, x + 14.0, EDGE + 29.0, 15.0, Weight.MEDIUM, Painter.TEXT);
        painter.icon(Icons.DOWN, x + typeWidth - 28.0, EDGE + 21.0, 16.0, Painter.MUTED);
        this.hit("type", x, EDGE + 11.0, typeWidth, 36.0, this.host::nextWorldType);
        x += typeWidth + 8.0;
        this.button(painter, "customize", x, EDGE + 11.0, customizeWidth, 36.0, customize, false, this.host.canCustomize(), 15.0, this.host::customize);
        x += customizeWidth + 8.0;
        this.button(painter, "packs", x, EDGE + 11.0, packsWidth, 36.0, packs, false, true, 15.0, this.host::chooseDataPacks);
    }

    private void paintTools(Painter painter) {
        double y = EDGE + 58.0 + 12.0;
        double room = this.height - y - EDGE;
        double row = Math.min(67.0, (room - 16.0) / TOOLS.length);
        painter.panel(EDGE, y, RAIL, row * TOOLS.length + 14.0);
        y += 8.0;

        for (StrokeKind kind : TOOLS) {
            boolean active = kind == this.editor.tool();
            boolean usable = kind == null || this.host.canSearch();
            Object id = "tool" + kind;

            if (active || this.isHovered(id)) {
                painter.box(EDGE + 8.0, y, RAIL - 16.0, row - 2.0, 10.0, active ? Painter.ACCENT : Painter.FIELD);
            }

            int color = active ? Painter.ON_ACCENT : usable ? Painter.TEXT : Painter.LINE;
            painter.icon(icon(kind), EDGE + RAIL / 2.0 - 11.0, y + (row - 2.0) / 2.0 - 21.0, 22.0, color);
            painter.centered(Painter.fit(this.name(kind), 13.0, Weight.MEDIUM, RAIL - 18.0), EDGE + RAIL / 2.0, y + (row - 2.0) / 2.0 + 14.0, 13.0, Weight.MEDIUM, color);

            if (usable) {
                this.hit(id, EDGE + 8.0, y, RAIL - 16.0, row - 2.0, () -> {
                    this.editor.choose(kind);
                    this.clearResult();
                    this.scroll = 0.0;
                    this.repaint();
                });
            }

            y += row;
        }
    }

    private void paintSide(Painter painter) {
        double x = this.width - EDGE - SIDE;
        double sideHeight = this.height - EDGE * 2.0;
        painter.panel(x, EDGE, SIDE, sideHeight);
        double footer = this.result != null ? 180.0 : this.isSearching() ? 242.0 : 172.0;
        double top = EDGE + 6.0;
        double bottom = EDGE + sideHeight - footer;
        this.scrollArea = new double[]{top, bottom};
        this.scroll = Math.clamp(this.scroll, 0.0, Math.max(0.0, this.scrollEnd));
        painter.clip(x, top, SIDE, bottom - top);
        double y = EDGE + 20.0 - this.scroll;
        int before = this.hits.size();
        double end = this.result != null ? this.paintResult(painter, x + 20.0, y) : this.paintSettings(painter, x + 20.0, y);
        painter.unclip();

        // What scrolled out of sight cannot be clicked.
        for (int i = this.hits.size() - 1; i >= before; i--) {
            Hit clipped = this.hits.get(i).clipped(top, bottom);

            if (clipped == null) {
                this.hits.remove(i);
            } else {
                this.hits.set(i, clipped);
            }
        }

        double next = Math.max(0.0, end + this.scroll - bottom + 12.0);

        if (next > 0.0) {
            double part = (bottom - top) / (bottom - top + next);
            painter.box(x + SIDE - 8.0, top + 6.0 + (bottom - top - 12.0) * (1.0 - part) * (this.scroll / next), 4.0, (bottom - top - 12.0) * part, 2.0, Painter.LINE);
        }

        if (next < this.scroll) {
            this.panelsChanged = true;
        }

        this.scrollEnd = next;
        this.paintFooter(painter, x + 20.0, bottom);
    }

    private double paintSettings(Painter painter, double x, double y) {
        StrokeKind kind = this.editor.kind();
        Stroke stroke = this.editor.stroke();

        if (kind != null) {
            painter.text(this.name(kind), x, y + 14.0, 22.0, Weight.BOLD, Painter.TEXT);

            if (stroke != null) {
                int index = this.editor.selectedStroke();
                this.iconButton(painter, "trash", Icons.TRASH, x + INNER - 34.0, y - 3.0, 34.0, 34.0, true, () -> {
                    this.editor.deleteStroke(index);
                    this.repaint();
                });
            }

            y += 44.0;

            if (this.editor.point() != null) {
                y = this.paintPoints(painter, stroke, x, y);
                y = this.paintStrictness(painter, stroke, x, y);

                if (stroke.points().size() > 1) {
                    y = this.paintLineRule(painter, stroke, x, y);
                }
            } else {
                y = this.wrapped(painter, this.host.text(kind == StrokeKind.STRUCTURE ? "hint.structure" : "hint.draw"), x, y) + 14.0;
            }

            y = this.paintShape(painter, kind, x, y);
        } else {
            painter.text(this.host.text("seed"), x, y + 14.0, 22.0, Weight.BOLD, Painter.TEXT);
            y = this.wrapped(painter, this.host.text("hint.select"), x, y + 44.0) + 14.0;
        }

        if (stroke == null) {
            y = this.paintSeed(painter, x, y) + 10.0;
            this.button(painter, "random", x, y, INNER / 2.0 - 5.0, 42.0, this.host.text("button.random"), false, true, 15.0, this.host::showRandomSeed);
            this.button(painter, "use", x + INNER / 2.0 + 5.0, y, INNER / 2.0 - 5.0, 42.0, this.host.text("button.use"), false, true, 15.0, this.host::useSeed);
            y += 60.0;
        }

        if (this.editor.sketch().isEmpty()) {
            return y;
        }

        painter.box(x, y, INNER, 1.0, 0.0, Painter.LINE);
        painter.text(this.host.text("drawing.title"), x, y + 26.0, 18.0, Weight.BOLD, Painter.TEXT);
        return this.paintList(painter, x, y + 48.0);
    }

    /** At most four points fit next to each other, so longer lines show the ones around the selected one. */
    private double paintPoints(Painter painter, Stroke stroke, double x, double y) {
        int count = stroke.points().size();
        int shown = Math.min(4, count);
        int first = Math.clamp(this.editor.selectedPoint() - 1, 0, count - shown);
        boolean arrows = count > shown;
        double left = arrows ? x + 26.0 : x;
        double space = arrows ? INNER - 52.0 : INNER;
        double wide = (space - 8.0 * (shown - 1)) / shown;

        if (arrows) {
            this.iconButton(painter, "previous", Icons.LEFT, x - 4.0, y, 26.0, 80.0, this.editor.selectedPoint() > 0, () -> this.selectPoint(this.editor.selectedPoint() - 1));
            this.iconButton(painter, "following", Icons.RIGHT, x + INNER - 22.0, y, 26.0, 80.0, this.editor.selectedPoint() < count - 1, () -> this.selectPoint(this.editor.selectedPoint() + 1));
        }

        for (int i = 0; i < shown; i++) {
            int index = first + i;
            Stroke.Point point = stroke.points().get(index);
            boolean active = index == this.editor.selectedPoint();
            double boxX = left + i * (wide + 8.0);
            Object id = "point" + index;
            painter.box(boxX, y, wide, 80.0, 10.0, active ? Painter.ACCENT : this.isHovered(id) ? Painter.HOVER : Painter.FIELD);
            int muted = active ? Painter.ON_ACCENT : Painter.MUTED;
            painter.centered(Painter.fit(this.host.text("point", index + 1), 13.0, Weight.MEDIUM, wide - 6.0), boxX + wide / 2.0, y + 18.0, 13.0, Weight.MEDIUM, muted);
            painter.centered(Painter.fit(this.name(point.strictness()), 13.0, Weight.MEDIUM, wide - 6.0), boxX + wide / 2.0, y + (stroke.kind().hasHeights() ? 63.0 : 46.0), 13.0, Weight.MEDIUM, muted);

            if (stroke.kind().hasHeights()) {
                painter.centered(Integer.toString(point.height()), boxX + wide / 2.0, y + 40.0, 20.0, Weight.BOLD, active ? Painter.ON_ACCENT : Painter.TEXT);
            }

            this.hit(id, boxX, y, wide, 80.0, () -> this.selectPoint(index));
        }

        return y + 96.0;
    }

    private void selectPoint(int index) {
        this.editor.select(this.editor.selectedStroke(), Math.clamp(index, 0, this.editor.stroke().points().size() - 1));
        this.repaint();
    }

    private double paintStrictness(Painter painter, Stroke stroke, double x, double y) {
        Stroke.Point point = this.editor.point();
        boolean heights = stroke.kind().hasHeights();
        boolean several = stroke.points().size() > 1;
        double cardHeight = 165.0 + (heights ? 108.0 : 0.0) + (several ? 52.0 : 0.0);
        painter.outline(x + 0.75, y + 0.75, INNER - 1.5, cardHeight - 1.5, 12.0, 1.5, Painter.ACCENT);
        double inX = x + 14.0;
        double in = INNER - 28.0;
        painter.text(this.host.text("strictness.title", this.editor.selectedPoint() + 1), inX, y + 24.0, 16.0, Weight.BOLD, Painter.TEXT);
        painter.box(inX, y + 44.0, in, 42.0, 9.0, Painter.FIELD);
        double part = (in - 6.0) / 4.0;

        for (Strictness strictness : Strictness.values()) {
            this.choice(painter, strictness, inX + 3.0 + part * strictness.ordinal(), y + 47.0, part, 36.0, this.name(strictness),
                    strictness == point.strictness(), Painter.ACCENT, Painter.ON_ACCENT, () -> {
                        this.editor.changePoint(old -> old.withStrictness(strictness));
                        this.editor.endChange();
                        this.repaint();
                    });
        }

        painter.text(Painter.fit(this.host.text("strictness." + point.strictness().name().toLowerCase(Locale.ROOT) + ".hint"), 14.0, Weight.REGULAR, in),
                inX, y + 103.0, 14.0, Weight.REGULAR, Painter.MUTED);
        double rowY = y + 121.0;

        if (heights) {
            this.slider(painter, "height", inX, rowY, in, this.host.text("slider.height"), "Y " + point.height(), point.height(), this.host.lowest(), this.host.highest(), false,
                    value -> this.editor.changePoint(old -> old.withHeight(value)));
            this.slider(painter, "heightOff", inX, rowY + 54.0, in, this.host.text("slider.height_off"), this.blocks(point.heightOff()), point.heightOff(), 0, 100, false,
                    value -> this.editor.changePoint(old -> old.withHeightOff(value)));
            rowY += 108.0;
        }

        this.slider(painter, "placeOff", inX, rowY, in, this.host.text("slider.place_off"), this.blocks(point.placeOff()), point.placeOff(), 16, 1500, true,
                value -> this.editor.changePoint(old -> old.withPlaceOff(value)));

        if (several) {
            this.button(painter, "all", inX, rowY + 50.0, in, 38.0, this.host.text("button.all"), false, true, 15.0, () -> {
                this.editor.useForAll();
                this.editor.endChange();
                this.repaint();
            });
        }

        return y + cardHeight + 18.0;
    }

    private double paintLineRule(Painter painter, Stroke stroke, double x, double y) {
        LineRule chosen = stroke.shape().line();
        painter.text(this.host.text("line.title"), x, y + 9.0, 16.0, Weight.BOLD, Painter.TEXT);
        painter.box(x, y + 27.0, INNER, 42.0, 9.0, Painter.FIELD);
        double part = (INNER - 6.0) / LineRule.values().length;

        for (LineRule rule : LineRule.values()) {
            this.choice(painter, rule, x + 3.0 + part * rule.ordinal(), y + 30.0, part, 36.0, this.host.text("line." + rule.name().toLowerCase(Locale.ROOT)),
                    rule == chosen, Painter.ACCENT, Painter.ON_ACCENT, () -> {
                        this.editor.changeShape(shape -> shape.withLine(rule));
                        this.editor.endChange();
                        this.repaint();
                    });
        }

        painter.text(Painter.fit(this.host.text("line." + chosen.name().toLowerCase(Locale.ROOT) + ".hint"), 14.0, Weight.REGULAR, INNER),
                x, y + 86.0, 14.0, Weight.REGULAR, Painter.MUTED);
        return y + 112.0;
    }

    private String blocks(int count) {
        return this.host.text("blocks", count);
    }

    private double paintShape(Painter painter, StrokeKind kind, double x, double y) {
        Stroke.Shape shape = this.editor.shape();

        if (kind != StrokeKind.STRUCTURE) {
            this.slider(painter, "width", x, y, INNER, this.host.text("slider.width"), this.blocks((int) shape.width()), (int) shape.width(), 4, WIDEST, true,
                    value -> this.editor.changeShape(old -> old.withWidth(value)));
            y += 56.0;
        }

        if (kind.hasEdge()) {
            this.slider(painter, "edge", x, y, INNER, this.host.text(kind == StrokeKind.CANYON ? "slider.walls" : "slider.banks"), this.blocks((int) shape.edge()),
                    (int) shape.edge(), 4, WIDEST / 4, true, value -> this.editor.changeShape(old -> old.withEdge(value)));
            y += 56.0;
        }

        if (kind == StrokeKind.CANYON) {
            this.slider(painter, "depth", x, y, INNER, this.host.text("slider.depth"), this.blocks(shape.depth()), shape.depth(), 10, 250, false,
                    value -> this.editor.changeShape(old -> old.withDepth(value)));
            y += 56.0;
        }

        if (kind == StrokeKind.MOUNTAINS) {
            int steep = shape.steepness();
            this.slider(painter, "steepness", x, y, INNER, this.host.text("slider.steepness"),
                    this.host.text(steep < 5 ? "steepness.any" : steep < 35 ? "steepness.gentle" : steep < 70 ? "steepness.steep" : "steepness.cliffs"), steep, 0, 100, false,
                    value -> this.editor.changeShape(old -> old.withSteepness(value < 5 ? 0 : value)));
            y += 56.0;
        }

        String label = this.host.text(kind == StrokeKind.STRUCTURE ? "choice.structure" : "choice.biome");
        painter.box(x, y, INNER, 44.0, 10.0, this.isHovered("biome") ? Painter.HOVER : Painter.FIELD);
        painter.text(label, x + 14.0, y + 22.0, 15.0, Weight.REGULAR, Painter.MUTED);
        painter.right(Painter.fit(this.host.choiceName(kind, shape.id()), 15.0, Weight.SEMIBOLD, INNER - 70.0 - Painter.textWidth(label, 15.0, Weight.REGULAR)),
                x + INNER - 36.0, y + 22.0, 15.0, Weight.SEMIBOLD, Painter.TEXT);
        painter.icon(Icons.DOWN, x + INNER - 29.0, y + 14.0, 16.0, Painter.MUTED);
        this.hit("biome", x, y, INNER, 44.0, () -> {
            this.choosing = true;
            this.choiceScroll = 0.0;
            this.focus("choice", "");
        });
        return y + 62.0;
    }

    private double paintList(Painter painter, double x, double y) {
        List<Stroke> strokes = this.editor.sketch().strokes();
        int report = 0;

        for (int i = 0; i < strokes.size(); i++) {
            int index = i;
            Stroke stroke = strokes.get(i);
            boolean active = i == this.editor.selectedStroke();
            Object id = "stroke" + i;

            if (active || this.isHovered(id)) {
                painter.box(x, y, INNER, 62.0, 10.0, active ? Painter.FIELD : 0x8023292A);
            }

            painter.icon(icon(stroke.kind()), x + 12.0, y + 21.0, 20.0, color(stroke.kind()));
            painter.text(this.name(stroke.kind()), x + 46.0, y + 22.0, 16.0, Weight.SEMIBOLD, Painter.TEXT);
            String subtitle = this.describe(stroke);

            if (this.result != null) {
                SeedSearch.StrokeReport found = Sketch.isWish(stroke) ? this.result.reports.get(report++) : null;

                if (found != null) {
                    long missed = found.points().stream().filter(point -> !point.right()).count();
                    subtitle = missed > 0 ? this.host.text("result.missed", missed, found.points().size()) : this.host.text(found.hasLine() ? "result.all" : "result.gaps");
                    painter.right(percent(found.score()) + "%", x + INNER - 12.0, y + 31.0, 18.0, Weight.BOLD, missed == 0 && found.hasLine() ? Painter.GOOD : Painter.ACCENT);
                }
            }

            painter.text(Painter.fit(subtitle, 14.0, Weight.REGULAR, INNER - 120.0), x + 46.0, y + 42.0, 14.0, Weight.REGULAR, Painter.MUTED);
            this.hit(id, x, y, INNER, 62.0, () -> {
                this.editor.select(index, 0);
                this.repaint();
            });
            y += 66.0;
        }

        return y;
    }

    private String describe(Stroke stroke) {
        int count = stroke.points().size();
        String points = this.host.text(count == 1 ? "drawing.point" : "drawing.points", count);

        if (!Sketch.isWish(stroke)) {
            return this.host.text("drawing.unfinished");
        }

        if (!stroke.kind().hasHeights()) {
            return this.host.choiceName(stroke.kind(), stroke.shape().id());
        }

        int low = stroke.points().stream().mapToInt(Stroke.Point::height).min().orElse(0);
        int high = stroke.points().stream().mapToInt(Stroke.Point::height).max().orElse(0);
        return points + ", Y " + (low == high ? low : this.host.text("drawing.range", low, high));
    }

    public static int percent(double score) {
        // Rounded down, so only a perfect match is called 100%.
        return (int) (score * 100.0 + 1.0e-6);
    }

    private double paintSeed(Painter painter, double x, double y) {
        boolean typing = "seed".equals(this.field);
        String seed = typing ? this.typed : Long.toString(this.host.seed());
        painter.box(x, y, INNER, 46.0, 10.0, this.isHovered("seed") ? Painter.HOVER : Painter.FIELD);

        if (typing) {
            painter.outline(x + 0.75, y + 0.75, INNER - 1.5, 44.5, 10.0, 1.5, Painter.ACCENT);
            painter.box(x + 15.0 + Painter.textWidth(seed, 16.0, Weight.SEMIBOLD), y + 13.0, 2.0, 20.0, 1.0, Painter.ACCENT);
        }

        painter.text(seed, x + 14.0, y + 23.0, 16.0, Weight.SEMIBOLD, Painter.TEXT);
        this.hit("seed", x, y, INNER - 46.0, 46.0, () -> this.focus("seed", Long.toString(this.host.seed())));
        this.iconButton(painter, "copy", Icons.COPY, x + INNER - 44.0, y + 3.0, 40.0, 40.0, true, () -> this.host.copy(Long.toString(this.host.seed())));
        return y + 46.0;
    }

    private double paintResult(Painter painter, double x, double y) {
        if (!this.flying) {
            if (this.scroll > 0.0) {
                painter.box(x, y, INNER, 186.0, 10.0, Painter.FIELD);
            } else {
                painter.unclip();
                painter.hole(x, y, INNER, 186.0, 10.0);
                painter.clip(x - 20.0, this.scrollArea[0], SIDE, this.scrollArea[1] - this.scrollArea[0]);
            }

            this.hit("small", x, y, INNER, 186.0, () -> this.setFlying(true));
            y += 204.0;
        }

        boolean good = this.result.match.complete();
        painter.text(this.host.text(good ? "result.match" : "result.closest", percent(this.result.match.score())), x, y + 18.0, good ? 34.0 : 26.0, Weight.BOLD, good ? Painter.GOOD : Painter.ACCENT);
        painter.text(Painter.fit(this.host.text(good ? "result.seeds" : "result.incomplete", this.number(this.result.seeds)), 15.0, Weight.REGULAR, INNER),
                x, y + 50.0, 15.0, Weight.REGULAR, Painter.MUTED);
        y = this.paintList(painter, x, y + 74.0);
        SeedSearch.StrokeReport report = this.selectedReport();

        if (report == null) {
            return y;
        }

        Stroke stroke = this.editor.stroke();
        boolean heights = stroke.kind().hasHeights();
        painter.box(x, y + 6.0, INNER, 1.0, 0.0, Painter.LINE);
        painter.text(this.host.text("result.points"), x, y + 32.0, 18.0, Weight.BOLD, Painter.TEXT);

        if (heights) {
            painter.right(this.host.text("result.columns"), x + INNER - 26.0, y + 32.0, 14.0, Weight.REGULAR, Painter.MUTED);
        }

        y += 62.0;

        for (int i = 0; i < stroke.points().size(); i++) {
            Stroke.Point point = stroke.points().get(i);
            SeedSearch.PointReport found = report.points().get(i);
            painter.text(this.host.text("point", i + 1) + "  " + this.name(point.strictness()), x, y, 15.0, Weight.REGULAR, Painter.MUTED);

            if (heights) {
                painter.right(point.height() + " / " + found.height(), x + INNER - 26.0, y, 15.0, Weight.SEMIBOLD, Painter.TEXT);
            }

            painter.icon(found.right() ? Icons.CHECK : Icons.CROSS, x + INNER - 17.0, y - 8.0, 16.0, found.right() ? Painter.GOOD : Painter.ACCENT);
            y += 29.0;
        }

        if (!report.line().isEmpty()) {
            painter.text(this.host.text("line.title"), x, y, 15.0, Weight.REGULAR, Painter.MUTED);
            painter.right(report.rightParts() * 100 / report.line().size() + "%", x + INNER - 26.0, y, 15.0, Weight.SEMIBOLD, Painter.TEXT);
            painter.icon(report.hasLine() ? Icons.CHECK : Icons.CROSS, x + INNER - 17.0, y - 8.0, 16.0, report.hasLine() ? Painter.GOOD : Painter.ACCENT);
            y += 29.0;
        }

        return y;
    }

    private SeedSearch.StrokeReport selectedReport() {
        if (this.result == null || this.editor.stroke() == null || !Sketch.isWish(this.editor.stroke())) {
            return null;
        }

        int index = (int) this.editor.sketch().strokes().stream().limit(this.editor.selectedStroke()).filter(Sketch::isWish).count();
        return this.result.reports.get(index);
    }

    private String number(long number) {
        return String.format(Locale.ROOT, "%,d", number);
    }

    private void paintFooter(Painter painter, double x, double top) {
        painter.box(x, top, INNER, 1.0, 0.0, Painter.LINE);

        if (this.result != null) {
            this.paintSeed(painter, x, top + 14.0);
            this.button(painter, "use", x, top + 70.0, INNER, 48.0, this.host.text("button.use"), true, true, 16.0, this.host::useSeed);
            this.button(painter, "again", x, top + 126.0, INNER / 2.0 - 5.0, 42.0, this.host.text("button.again"), false, true, 15.0, this.host::startSearch);
            this.button(painter, "edit", x + INNER / 2.0 + 5.0, top + 126.0, INNER / 2.0 - 5.0, 42.0, this.host.text("button.edit"), false, true, 15.0, () -> {
                this.clearResult();
                this.scroll = 0.0;
            });
            return;
        }

        double y = top + 14.0;

        if (this.isSearching()) {
            String first = this.waiting ? this.host.text("search.waiting") : this.progress.best < 0 ? this.host.text("search.nothing")
                    : this.host.text(this.progress.complete ? "search.best" : "search.closest", this.progress.best);
            painter.text(Painter.fit(first, 16.0, Weight.BOLD, INNER), x, y + 10.0, 16.0, Weight.BOLD, this.progress != null && this.progress.complete ? Painter.GOOD : Painter.TEXT);

            if (this.progress != null) {
                painter.text(Painter.fit(this.host.text("search.speed", this.number(this.progress.seeds), this.number(this.progress.perSecond)), 14.0, Weight.REGULAR, INNER),
                        x, y + 32.0, 14.0, Weight.REGULAR, Painter.MUTED);
                String card = this.host.text(switch (this.progress.card) {
                    case RUNS -> "search.graphics";
                    case PREPARES -> "search.preparing";
                    case OFF -> "search.processor";
                });
                painter.text(Painter.fit(card, 14.0, Weight.REGULAR, INNER), x, y + 52.0, 14.0, Weight.REGULAR, Painter.MUTED);
            }

            y += 70.0;
        }

        this.slider(painter, "cutoff", x, y, INNER, this.host.text("slider.cutoff"), this.host.cutoff() + "%", this.host.cutoff(), 50, 100, false, this.host::setCutoff);
        y += 46.0;
        int graphics = this.host.graphics();
        String used = graphics < 0 ? this.host.text("graphics.unusable") : graphics == 0 ? this.host.text("graphics.off") : graphics + "%";
        this.slider(painter, "graphics", x, y, INNER, this.host.text("slider.graphics"), used, Math.max(0, graphics), 0, 100, false, this.host::setGraphics);
        y += 46.0;

        if (this.isSearching()) {
            this.button(painter, "stop", x, y, INNER, 48.0, this.host.text("button.stop"), false, true, 16.0, this.host::stopSearch);
        } else {
            boolean ready = this.host.canSearch() && !this.editor.sketch().wishes().isEmpty();
            this.button(painter, "find", x, y, INNER, 48.0, this.host.text("button.search"), true, ready, 16.0, this.host::startSearch);
        }
    }

    // The height graph

    private double[] graphRange() {
        Stroke stroke = this.editor.stroke();
        SeedSearch.StrokeReport report = this.selectedReport();
        double low = this.host.seaLevel() - 5.0;
        double high = this.host.seaLevel() + 60.0;

        for (Stroke.Point point : stroke.points()) {
            low = Math.min(low, point.height() - 15.0);
            high = Math.max(high, point.height() + 45.0);
        }

        if (report != null) {
            low = Math.min(low, report.profile().stream().mapToInt(Integer::intValue).min().orElse(0) - 5.0);
            high = Math.max(high, report.profile().stream().mapToInt(Integer::intValue).max().orElse(0) + 10.0);
        }

        // Stays the same while a point is dragged, or it would run away from the mouse.
        return this.held != null && this.held.range != null ? this.held.range : new double[]{low, high};
    }

    private void paintGraph(Painter painter, double x, double y, double wide) {
        Stroke stroke = this.editor.stroke();
        painter.panel(x, y, wide, GRAPH);
        String title = this.host.text("graph.title");
        painter.text(title, x + 22.0, y + 28.0, 18.0, Weight.BOLD, Painter.TEXT);
        SeedSearch.StrokeReport report = this.selectedReport();
        double titleEnd = x + 34.0 + Painter.textWidth(title, 18.0, Weight.BOLD);
        painter.text(Painter.fit(this.host.text(report == null ? "graph.hint" : "graph.result"), 15.0, Weight.REGULAR, x + wide - titleEnd - 12.0), titleEnd, y + 28.0, 15.0, Weight.REGULAR, Painter.MUTED);

        double[] range = this.graphRange();
        double left = x + 70.0;
        double span = wide - 100.0;
        double top = y + 54.0;
        double tall = GRAPH - 54.0 - 24.0;
        int step = range[1] - range[0] > 260.0 ? 100 : range[1] - range[0] > 110.0 ? 50 : 25;

        for (int line = (int) Math.ceil(range[0] / step) * step; line <= range[1]; line += step) {
            double lineY = top + tall * (range[1] - line) / (range[1] - range[0]);
            painter.line(new double[][]{{left, lineY}, {left + span, lineY}}, 1.0, Painter.LINE, false);
            painter.right(Integer.toString(line), left - 12.0, lineY, 13.0, Weight.MEDIUM, Painter.MUTED);
        }

        List<Stroke.Point> points = stroke.points();
        double[] lengths = new StrokeLine(points).lengths();
        double length = Math.max(1.0, lengths[lengths.length - 1]);
        double[][] path = new double[points.size()][];
        double[][] band = new double[Math.max(2, points.size()) * 2][];

        for (int i = 0; i < path.length; i++) {
            Stroke.Point point = points.get(i);
            double pointX = points.size() == 1 ? left + span / 2.0 : left + span * lengths[i] / length;
            path[i] = new double[]{pointX, top + tall * (range[1] - point.height()) / (range[1] - range[0])};
            double off = tall * point.heightOff() / (range[1] - range[0]);

            if (points.size() == 1) {
                band = new double[][]{{left, path[i][1] - off}, {left + span, path[i][1] - off}, {left + span, path[i][1] + off}, {left, path[i][1] + off}};
            } else {
                band[i] = new double[]{pointX, path[i][1] - off};
                band[band.length - 1 - i] = new double[]{pointX, path[i][1] + off};
            }
        }

        painter.clip(x, top - 6.0, wide, tall + 12.0);

        if (report != null && points.size() > 1) {
            int count = report.profile().size();
            double[][] ground = new double[count][];
            double[][] below = new double[count + 2][];

            for (int i = 0; i < count; i++) {
                ground[i] = new double[]{left + span * i / (count - 1), top + tall * (range[1] - report.profile().get(i)) / (range[1] - range[0])};
                below[i] = ground[i];
            }

            below[count] = new double[]{left + span, top + tall};
            below[count + 1] = new double[]{left, top + tall};
            painter.area(below, 0x478FD46B);
            painter.area(band, 0x1CFFFFFF);
            painter.line(ground, 3.0, Painter.GOOD, false);

            for (int i = 0; i < report.line().size(); i++) {
                if (!report.line().get(i)) {
                    // The parts where the line has a gap.
                    int from = i * (count - 1) / report.line().size();
                    int to = (i + 1) * (count - 1) / report.line().size();
                    painter.line(Arrays.copyOfRange(ground, from, to + 1), 4.0, Painter.ACCENT, false);
                }
            }
        } else {
            painter.area(band, 0x38FF7A4D);
        }

        double sea = top + tall * (range[1] - this.host.seaLevel()) / (range[1] - range[0]);
        painter.line(new double[][]{{left, sea}, {left + span, sea}}, 2.0, 0x906FB4FF, true);
        painter.unclip();
        painter.text(Painter.fit(this.host.text("graph.sea", this.host.seaLevel()), 13.0, Weight.MEDIUM, 160.0), left, y + GRAPH - 10.0, 13.0, Weight.MEDIUM, Painter.WATER);

        if (path.length > 1) {
            painter.line(path, 4.0, Painter.WHITE, false);
        }

        for (int i = 0; i < path.length; i++) {
            int index = i;
            boolean active = i == this.editor.selectedPoint();
            painter.circle(path[i][0], path[i][1], active ? 14.0 : 11.0, Painter.WHITE);
            painter.circle(path[i][0], path[i][1], active ? 10.0 : 7.5, active ? Painter.ACCENT : Painter.DARK);
            Hit hit = new Hit("graph" + i, path[i][0] - 18.0, path[i][1] - 18.0, 36.0, 36.0, () -> this.selectPoint(index), null, mouse -> {
                double height = range[1] - (mouse - top) / tall * (range[1] - range[0]);
                this.editor.changePoint(point -> point.withHeight(Math.clamp(Math.round(height), this.host.lowest(), this.host.highest())));
                this.repaint();
            }, range);

            if (this.result == null) {
                this.hits.add(hit);
            } else {
                this.hit("graph" + i, hit.x, hit.y, hit.width, hit.height, () -> this.selectPoint(index));
            }
        }

        if (this.editor.point() != null && report == null) {
            double[] place = path[this.editor.selectedPoint()];
            String text = "Y " + this.editor.point().height();
            double textWidth = Painter.textWidth(text, 16.0, Weight.BOLD) + 20.0;
            double labelX = place[0] + 24.0 + textWidth > x + wide - 8.0 ? place[0] - 24.0 - textWidth : place[0] + 24.0;
            double labelY = Math.max(y + 48.0, place[1] - 34.0);
            painter.box(labelX, labelY, textWidth, 30.0, 8.0, Painter.ACCENT);
            painter.text(text, labelX + 10.0, labelY + 15.0, 16.0, Weight.BOLD, Painter.ON_ACCENT);
        }
    }

    // The list of biomes or structures

    private List<String> matchingChoices() {
        StrokeKind kind = this.editor.kind();
        String wanted = "choice".equals(this.field) ? this.typed.toLowerCase(Locale.ROOT).strip() : "";
        List<String> matching = new ArrayList<>();

        if (wanted.isEmpty() && kind != StrokeKind.STRUCTURE && kind != StrokeKind.BIOME) {
            matching.add(null);
        }

        for (String id : this.host.choices(kind)) {
            if (id.contains(wanted) || this.host.choiceName(kind, id).toLowerCase(Locale.ROOT).contains(wanted)) {
                matching.add(id);
            }
        }

        return matching;
    }

    private void paintChoices(Painter painter) {
        double wide = 460.0;
        double tall = Math.min(720.0, this.height - 80.0);
        double x = (this.width - wide) / 2.0;
        double y = (this.height - tall) / 2.0;
        StrokeKind kind = this.editor.kind();
        this.hits.clear();
        painter.box(0.0, 0.0, this.width, this.height, 0.0, 0x90000000);
        this.hit("outside", 0.0, 0.0, this.width, this.height, this::stopChoosing);
        painter.panel(x, y, wide, tall);
        this.hit("list", x, y, wide, tall, () -> {
        });
        painter.text(this.host.text(kind == StrokeKind.STRUCTURE ? "choice.structure.title" : "choice.biome.title"), x + 22.0, y + 34.0, 22.0, Weight.BOLD, Painter.TEXT);
        this.iconButton(painter, "close", Icons.CROSS, x + wide - 56.0, y + 14.0, 40.0, 40.0, true, this::stopChoosing);
        painter.box(x + 20.0, y + 64.0, wide - 40.0, 46.0, 10.0, Painter.FIELD);
        painter.icon(Icons.SEARCH, x + 34.0, y + 78.0, 18.0, Painter.MUTED);
        painter.text(this.typed.isEmpty() ? this.host.text("choice.search") : this.typed, x + 64.0, y + 87.0, 16.0, Weight.MEDIUM, this.typed.isEmpty() ? Painter.MUTED : Painter.TEXT);
        painter.box(x + 65.0 + Painter.textWidth(this.typed, 16.0, Weight.MEDIUM), y + 77.0, 2.0, 20.0, 1.0, Painter.ACCENT);

        List<String> choices = this.matchingChoices();
        double top = y + 122.0;
        double room = tall - 134.0;
        double row = 42.0;
        this.choiceScroll = Math.clamp(this.choiceScroll, 0.0, Math.max(0.0, choices.size() * row - room));

        if (choices.isEmpty()) {
            painter.centered(this.host.text(this.host.choices(kind).isEmpty() ? "choice.loading" : "choice.nothing"), x + wide / 2.0, top + 40.0, 15.0, Weight.REGULAR, Painter.MUTED);
        }

        painter.clip(x, top, wide, room);

        for (int i = (int) (this.choiceScroll / row); i < choices.size() && i * row - this.choiceScroll < room; i++) {
            String id = choices.get(i);
            double rowY = top + i * row - this.choiceScroll;
            Object hitId = "choice" + i;

            if (this.isHovered(hitId) || Objects.equals(id, this.editor.shape().id())) {
                painter.box(x + 12.0, rowY, wide - 24.0, row - 2.0, 9.0, this.isHovered(hitId) ? Painter.HOVER : Painter.FIELD);
            }

            String mod = id == null || id.startsWith("minecraft:") ? "" : id.substring(0, id.indexOf(':'));
            painter.right(mod, x + wide - 26.0, rowY + 20.0, 13.0, Weight.REGULAR, Painter.MUTED);
            painter.text(Painter.fit(this.host.choiceName(kind, id), 16.0, Weight.MEDIUM, wide - 70.0 - Painter.textWidth(mod, 13.0, Weight.REGULAR)), x + 26.0, rowY + 20.0, 16.0, Weight.MEDIUM, Painter.TEXT);
            Hit hit = new Hit(hitId, x + 12.0, rowY, wide - 24.0, row - 2.0, () -> this.pick(id), null, null, null).clipped(top, top + room);

            if (hit != null) {
                this.hits.add(hit);
            }
        }

        painter.unclip();
    }

    private void pick(String id) {
        this.editor.changeShape(shape -> shape.withId(id));
        this.editor.endChange();
        this.stopChoosing();
    }

    private void stopChoosing() {
        this.choosing = false;
        this.field = null;
        this.repaint();
    }

    // Small parts

    private boolean isHovered(Object id) {
        return id.equals(this.hovered);
    }

    private void hit(Object id, double x, double y, double width, double height, Runnable press) {
        this.hits.add(new Hit(id, x, y, width, height, press, null, null, null));
    }

    private void button(Painter painter, Object id, double x, double y, double width, double height, String text, boolean main, boolean usable, double size, Runnable press) {
        boolean hover = usable && this.isHovered(id);
        painter.box(x, y, width, height, 10.0, !usable ? 0xFF1C2122 : main ? hover ? 0xFFFF9470 : Painter.ACCENT : hover ? Painter.HOVER : Painter.FIELD);
        painter.centered(Painter.fit(text, size, main ? Weight.SEMIBOLD : Weight.MEDIUM, width - 16.0), x + width / 2.0, y + height / 2.0, size, main ? Weight.SEMIBOLD : Weight.MEDIUM,
                !usable ? 0xFF66706E : main ? Painter.ON_ACCENT : Painter.TEXT);

        if (usable) {
            this.hit(id, x, y, width, height, press);
        }
    }

    private void iconButton(Painter painter, Object id, Icons icon, double x, double y, double width, double height, boolean usable, Runnable press) {
        if (usable && this.isHovered(id)) {
            painter.box(x, y, width, height, 9.0, Painter.FIELD);
        }

        painter.icon(icon, x + width / 2.0 - 10.0, y + height / 2.0 - 10.0, 20.0, usable ? Painter.TEXT : 0xFF59625F);

        if (usable) {
            this.hit(id, x, y, width, height, press);
        }
    }

    private void choice(Painter painter, Object id, double x, double y, double width, double height, String text, boolean active, int background, int color, Runnable press) {
        if (active || this.isHovered(id)) {
            painter.box(x, y, width, height, 8.0, active ? background : Painter.HOVER);
        }

        painter.centered(Painter.fit(text, 15.0, Weight.SEMIBOLD, width - 4.0), x + width / 2.0, y + height / 2.0, 15.0, Weight.SEMIBOLD, active ? color : Painter.TEXT);
        this.hit(id, x, y, width, height, press);
    }

    /** @param growing whether large numbers are further apart, so small ones stay easy to pick */
    private void slider(Painter painter, Object id, double x, double y, double width, String label, String value, int number, int lowest, int highest, boolean growing, IntConsumer change) {
        double part = Math.clamp(growing ? Math.log((double) Math.max(number, lowest) / lowest) / Math.log((double) highest / lowest)
                : (double) (number - lowest) / (highest - lowest), 0.0, 1.0);
        painter.text(Painter.fit(label, 15.0, Weight.REGULAR, width - 12.0 - Painter.textWidth(value, 15.0, Weight.SEMIBOLD)), x, y + 9.0, 15.0, Weight.REGULAR, Painter.MUTED);
        painter.right(value, x + width, y + 9.0, 15.0, Weight.SEMIBOLD, Painter.TEXT);
        double start = x + 9.0;
        double span = width - 18.0;
        painter.box(x, y + 27.0, width, 6.0, 3.0, Painter.LINE);
        painter.box(x, y + 27.0, 9.0 + span * part, 6.0, 3.0, Painter.ACCENT);
        painter.circle(start + span * part, y + 30.0, this.isHovered(id) ? 10.5 : 9.0, Painter.WHITE);
        this.hits.add(new Hit(id, x - 6.0, y + 16.0, width + 12.0, 28.0, null, mouse -> {
            double chosen = Math.clamp((mouse - start) / span, 0.0, 1.0);
            change.accept((int) Math.round(growing ? lowest * Math.pow((double) highest / lowest, chosen) : lowest + (highest - lowest) * chosen));
            this.repaint();
        }, null, null));
    }

    private double wrapped(Painter painter, String text, double x, double y) {
        StringBuilder line = new StringBuilder();

        for (String word : text.split(" ")) {
            if (!line.isEmpty() && Painter.textWidth(line + " " + word, 15.0, Weight.REGULAR) > INNER) {
                painter.text(line.toString(), x, y + 9.0, 15.0, Weight.REGULAR, Painter.MUTED);
                line.setLength(0);
                y += 21.0;
            }

            line.append(line.isEmpty() ? "" : " ").append(word);
        }

        painter.text(line.toString(), x, y + 9.0, 15.0, Weight.REGULAR, Painter.MUTED);
        return y + 21.0;
    }

    // Input. Everything returns whether the screen did something with it.

    private Hit hitAt(double x, double y) {
        for (int i = this.hits.size() - 1; i >= 0; i--) {
            if (this.hits.get(i).contains(x, y)) {
                return this.hits.get(i);
            }
        }

        return null;
    }

    /** Whether the mouse is on something that covers the map. */
    public boolean isOverPanel() {
        return this.choosing || this.isPanelAt(this.mouseX, this.mouseY);
    }

    private boolean isPanelAt(double x, double y) {
        return x > this.width - SIDE - EDGE * 2.0 || y < EDGE + 58.0 + 4.0 || this.hitAt(x, y) != null
                || !this.flying && x < EDGE + RAIL + 4.0 && y < EDGE + 58.0 + 12.0 + 67.0 * TOOLS.length + 14.0
                || !this.flying && this.showsGraph() && x > this.graphX() && y > this.height - EDGE - GRAPH;
    }

    public void mouseMoved(double pixelX, double pixelY) {
        this.mouseX = pixelX / this.scale;
        this.mouseY = pixelY / this.scale;
        Hit hit = this.held != null ? this.held : this.drawing || this.panning ? null : this.hitAt(this.mouseX, this.mouseY);
        Object id = hit == null ? null : hit.id;

        if (!Objects.equals(id, this.hovered)) {
            this.hovered = id;
            this.panelsChanged = true;
        }

        if (this.editor.isExtending() && !this.flying) {
            this.overlayChanged = true;
        }
    }

    public double blockX() {
        return this.view.blockX(this.mouseX, this.width);
    }

    public double blockZ() {
        return this.view.blockZ(this.mouseY, this.height);
    }

    public boolean mousePressed(double pixelX, double pixelY, int button) {
        this.mouseMoved(pixelX, pixelY);
        this.moved = false;

        if (this.isOverPanel()) {
            Hit hit = this.hitAt(this.mouseX, this.mouseY);

            if (this.field != null && !this.choosing && (hit == null || !hit.id.equals(this.field))) {
                this.stopTyping(true);
            }

            if (hit != null && button == LEFT) {
                this.held = hit;

                if (hit.press != null) {
                    hit.press.run();
                }

                if (hit.across != null) {
                    hit.across.accept(this.mouseX);
                }

                this.panelsChanged = true;
            }

            return true;
        }

        if (this.field != null) {
            this.stopTyping(true);
        }

        if (this.flying) {
            return false;
        }

        this.drawing = button == LEFT && this.result == null && this.editor.press(this.blockX(), this.blockZ(), this.view.blocksPerPixel());
        this.panning = !this.drawing;
        this.repaint();
        return true;
    }

    public boolean mouseDragged(double pixelX, double pixelY) {
        double oldX = this.mouseX;
        double oldY = this.mouseY;
        this.mouseMoved(pixelX, pixelY);
        this.moved |= Math.abs(this.mouseX - oldX) + Math.abs(this.mouseY - oldY) > 0.5;

        if (this.held != null) {
            if (this.held.across != null) {
                this.held.across.accept(this.mouseX);
            } else if (this.held.down != null && this.moved) {
                this.held.down.accept(this.mouseY);
            }

            return true;
        }

        if (this.drawing) {
            this.editor.drag(this.blockX(), this.blockZ(), this.view.blocksPerPixel());
            this.repaint();
            return true;
        }

        if (this.panning) {
            this.setView(this.view.moved(this.mouseX - oldX, this.mouseY - oldY));
            return true;
        }

        return false;
    }

    /** @return whether this was a click on an empty place of the map, which moves the eye there */
    public boolean mouseReleased(double pixelX, double pixelY, int button) {
        this.mouseMoved(pixelX, pixelY);
        this.editor.endChange();
        boolean click = this.panning && !this.moved && button == LEFT;

        if (this.drawing) {
            this.editor.release(this.view.blocksPerPixel());
        } else if (this.panning && !this.moved && button == RIGHT) {
            this.editor.finishStroke();
        }

        this.held = null;
        this.drawing = false;
        this.panning = false;
        this.repaint();
        return click;
    }

    /** @param sharper whether the selected line gets wider or narrower instead of zooming */
    public boolean mouseScrolled(double amount, boolean sharper) {
        if (this.choosing) {
            this.choiceScroll -= amount * 84.0;
            this.panelsChanged = true;
            return true;
        }

        if (this.mouseX > this.width - EDGE - SIDE && this.mouseY > this.scrollArea[0] && this.mouseY < this.scrollArea[1]) {
            this.scroll = Math.clamp(this.scroll - amount * 60.0, 0.0, Math.max(0.0, this.scrollEnd));
            this.panelsChanged = true;
            return true;
        }

        if (this.flying || this.isOverPanel()) {
            return this.isOverPanel();
        }

        if (sharper && this.editor.point() != null && this.result == null) {
            this.editor.changePoint(point -> point.withWidthFactor(point.widthFactor() * Math.pow(1.15, amount)));
            this.editor.endChange();
            this.repaint();
        } else {
            this.setView(this.view.zoomed(Math.pow(0.8, amount), this.mouseX, this.mouseY, this.width, this.height));
        }

        return true;
    }

    private void focus(Object field, String text) {
        this.field = field;
        this.typed = text;
        this.repaint();
    }

    private void stopTyping(boolean keep) {
        if ("seed".equals(this.field) && keep && !this.typed.isBlank() && !this.typed.equals(Long.toString(this.host.seed()))) {
            this.host.showSeed(this.typed);
        }

        this.field = null;
        this.panelsChanged = true;
    }

    public boolean charTyped(char letter) {
        if (this.field == null || letter < ' ' || this.typed.length() >= 40) {
            return this.field != null;
        }

        this.typed += letter;
        this.choiceScroll = 0.0;
        this.panelsChanged = true;
        return true;
    }

    /** @param control whether Ctrl, or Command on a Mac, is held */
    public boolean keyPressed(Key key, boolean control) {
        if (this.field != null) {
            switch (key) {
                case BACKSPACE -> this.typed = control || this.typed.isEmpty() ? "" : this.typed.substring(0, this.typed.length() - 1);
                case V -> this.typed = control ? (this.typed + this.host.paste()).lines().findFirst().orElse("") : this.typed;
                case ENTER -> {
                    if (this.choosing) {
                        List<String> matching = this.matchingChoices();

                        if (!matching.isEmpty()) {
                            this.pick(matching.getFirst());
                        }
                    } else {
                        this.stopTyping(true);
                    }
                }
                case ESCAPE -> {
                    this.choosing = false;
                    this.stopTyping(false);
                }
                default -> {
                }
            }

            this.typed = this.typed.length() > 40 ? this.typed.substring(0, 40) : this.typed;
            this.repaint();
            return true;
        }

        if (this.result != null || this.flying) {
            return false;
        }

        switch (key) {
            case BACKSPACE, DELETE -> this.editor.deleteSelected();
            case ENTER -> this.editor.finishStroke();
            case ESCAPE -> {
                if (this.editor.stroke() == null) {
                    return false;
                }

                this.editor.finishStroke();
            }
            case Z -> {
                if (!control) {
                    return false;
                }

                this.editor.undo();
            }
            case Y -> {
                if (!control) {
                    return false;
                }

                this.editor.redo();
            }
            default -> {
                return false;
            }
        }

        this.repaint();
        return true;
    }

    public enum Key {
        BACKSPACE,
        DELETE,
        ENTER,
        ESCAPE,
        V,
        Y,
        Z
    }

    /**
     * @param perSecond how fast it is now, not on average
     * @param best     how much the best world is alike in percent, or -1 when there is none yet
     * @param complete whether it has all strict points
     */
    public record Progress(long seeds, long perSecond, SeedSearch.BulkState card, int best, boolean complete) {
    }

    /** @param reports what was found for every stroke that asks for something */
    public record Result(SeedSearch.Match match, long seeds, List<SeedSearch.StrokeReport> reports) {
        public Result {
            reports = List.copyOf(reports);
        }
    }

    /**
     * Something that can be clicked.
     *
     * @param press  when the mouse goes down, or null
     * @param across gets the horizontal place of the mouse while it is held, or null
     * @param down   gets the vertical place of the mouse while it is held, or null
     * @param range  what the graph showed when this was made, or null
     */
    private record Hit(Object id, double x, double y, double width, double height, Runnable press, DoubleConsumer across, DoubleConsumer down, double[] range) {
        private boolean contains(double pointX, double pointY) {
            return pointX >= this.x && pointY >= this.y && pointX < this.x + this.width && pointY < this.y + this.height;
        }

        private Hit clipped(double top, double bottom) {
            double from = Math.max(this.y, top);
            double to = Math.min(this.y + this.height, bottom);
            return to <= from ? null : new Hit(this.id, this.x, from, this.width, to - from, this.press, this.across, this.down, this.range);
        }
    }
}
