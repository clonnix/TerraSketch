package io.github.clonnix.terrasketch.client.gui;

import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
import io.github.clonnix.terrasketch.core.sketch.StrokeLine;
import io.github.clonnix.terrasketch.core.view.MapView;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntSupplier;
import java.util.function.UnaryOperator;

/** The drawing on the map: what is in it, what is selected, and the line that is being drawn right now. */
final class SketchEditor {
    private static final int NONE = -1;
    private static final String USUAL_STRUCTURE = "minecraft:village_plains";
    /** The height of most land in a vanilla world, which the standard shapes are made for. */
    private static final int USUAL_LAND = 75;
    private static final int MAX_UNDO = 100;
    /** Points closer together than this many pixels say nothing new. */
    private static final double SPACING = 3.0;
    private static final double TOLERANCE = 1.2;
    private static final int DOTS = 3;

    private final Map<StrokeKind, Stroke.Shape> shapes = new EnumMap<>(StrokeKind.class);
    private final Deque<Sketch> undo = new ArrayDeque<>();
    private final List<Stroke.Point> drawing = new ArrayList<>();

    private Sketch sketch;
    private boolean started;
    private List<StrokeLine> lines = List.of();
    private StrokeKind kind = StrokeKind.MOUNTAINS;
    private int selected = NONE;
    private boolean shapeChanging;

    SketchEditor(Sketch sketch) {
        for (StrokeKind value : StrokeKind.values()) {
            this.shapes.put(value, value.standard());
        }

        this.shapes.computeIfPresent(StrokeKind.STRUCTURE, (kind, shape) -> shape.withId(USUAL_STRUCTURE));
        this.show(sketch);
    }

    /** Makes new strokes start with heights that fit the world. Only the first call does something. */
    void startWith(IntSupplier landHeight) {
        if (this.started) {
            return;
        }

        this.started = true;
        int raise = landHeight.getAsInt() - USUAL_LAND;

        if (raise > 20) {
            for (StrokeKind value : new StrokeKind[]{StrokeKind.MOUNTAINS, StrokeKind.HILLS, StrokeKind.LAND, StrokeKind.CANYON}) {
                this.shapes.put(value, value.standard().raised(raise));
            }
        }
    }

    Sketch sketch() {
        return this.sketch;
    }

    /** The kind that the settings belong to: the selected stroke, or else what is drawn next. */
    StrokeKind kind() {
        return this.selected == NONE ? this.kind : this.sketch.strokes().get(this.selected).kind();
    }

    Stroke.Shape shape() {
        return this.selected == NONE ? this.shapes.get(this.kind) : this.sketch.strokes().get(this.selected).shape();
    }

    boolean hasSelection() {
        return this.selected != NONE;
    }

    boolean canUndo() {
        return !this.undo.isEmpty();
    }

    void choose(StrokeKind kind) {
        this.kind = kind;
        this.selected = NONE;
    }

    /** Changes the selected stroke, and what new strokes of its kind start with. */
    void changeShape(UnaryOperator<Stroke.Shape> change) {
        Stroke.Shape shape = change.apply(this.shape());
        this.shapes.put(this.kind(), shape);

        if (this.selected != NONE) {
            Sketch next = this.sketch.replaced(this.selected, this.sketch.strokes().get(this.selected).withShape(shape));

            // Dragging a slider is one step to undo, not a hundred.
            if (this.shapeChanging) {
                this.show(next);
            } else {
                this.apply(next);
                this.shapeChanging = true;
            }
        }
    }

    /** To be called when the mouse is let go. */
    void endShapeChange() {
        this.shapeChanging = false;
    }

    void widen(double x, double z, double factor) {
        if (this.selected != NONE) {
            this.apply(this.sketch.replaced(this.selected, this.sketch.strokes().get(this.selected).widened(x, z, factor)));
        }
    }

    void deleteSelected() {
        if (this.selected != NONE) {
            int index = this.selected;
            this.selected = NONE;
            this.apply(this.sketch.without(index));
        }
    }

    void clear() {
        this.selected = NONE;
        this.apply(Sketch.EMPTY);
    }

    void undo() {
        if (!this.undo.isEmpty()) {
            this.selected = NONE;
            this.show(this.undo.pop());
        }
    }

    void move(double x, double z) {
        this.apply(this.sketch.moved(x, z));
    }

    private void apply(Sketch next) {
        this.undo.push(this.sketch);

        if (this.undo.size() > MAX_UNDO) {
            this.undo.removeLast();
        }

        this.show(next);
    }

    private void show(Sketch next) {
        this.sketch = next;
        this.lines = next.strokes().stream().map(stroke -> new StrokeLine(stroke.points())).toList();
    }

    void startLine(double x, double z) {
        this.drawing.clear();
        this.drawing.add(new Stroke.Point(x, z, 1.0));
    }

    void continueLine(double x, double z, double blocksPerPixel) {
        if (!this.drawing.isEmpty()) {
            Stroke.Point last = this.drawing.getLast();

            if (Math.hypot(last.x() - x, last.z() - z) >= SPACING * blocksPerPixel) {
                this.drawing.add(new Stroke.Point(x, z, 1.0));
            }
        }
    }

    /** Finishes a line, or treats it as a click if the mouse hardly moved. */
    void endLine(double blocksPerPixel) {
        if (this.drawing.isEmpty()) {
            return;
        }

        List<Stroke.Point> points = simplify(this.drawing, TOLERANCE * blocksPerPixel);
        this.drawing.clear();

        if (points.size() == 1) {
            this.click(points.getFirst(), blocksPerPixel);
        } else {
            this.selected = NONE;
            this.apply(this.sketch.with(new Stroke(this.kind, this.shapes.get(this.kind), points)));
        }
    }

    private void click(Stroke.Point point, double blocksPerPixel) {
        int hit = this.find(point.x(), point.z(), blocksPerPixel);

        if (hit != NONE || this.selected != NONE) {
            this.selected = hit;
        } else if (!this.kind.isLine()) {
            this.apply(this.sketch.with(new Stroke(this.kind, this.shapes.get(this.kind), List.of(point))));
        }
    }

    /** The stroke whose middle is closest. Everything is selected by its line, so large areas do not cover small ones. */
    private int find(double x, double z, double blocksPerPixel) {
        int best = NONE;
        double closest = 7.0 * blocksPerPixel;

        for (int i = 0; i < this.lines.size(); i++) {
            double distance = this.lines.get(i).edgeDistance(x, z, 0.0);

            if (distance < closest) {
                closest = distance;
                best = i;
            }
        }

        return best;
    }

    /** Leaves out points that lie on the line between their neighbors. */
    private static List<Stroke.Point> simplify(List<Stroke.Point> points, double tolerance) {
        if (points.size() < 3) {
            return List.copyOf(points);
        }

        Stroke.Point first = points.getFirst();
        Stroke.Point last = points.getLast();
        StrokeLine straight = new StrokeLine(List.of(first, last));
        int farthest = 0;
        double distance = 0.0;

        for (int i = 1; i < points.size() - 1; i++) {
            double away = straight.edgeDistance(points.get(i).x(), points.get(i).z(), 0.0);

            if (away > distance) {
                distance = away;
                farthest = i;
            }
        }

        if (distance <= tolerance) {
            return List.of(first, last);
        }

        List<Stroke.Point> result = new ArrayList<>(simplify(points.subList(0, farthest + 1), tolerance));
        result.removeLast();
        result.addAll(simplify(points.subList(farthest, points.size()), tolerance));
        return result;
    }

    void draw(GuiGraphics graphics, MapView view, Area area) {
        graphics.enableScissor(area.x(), area.y(), area.x() + area.width(), area.y() + area.height());

        for (int i = 0; i < this.lines.size(); i++) {
            Stroke stroke = this.sketch.strokes().get(i);
            boolean active = i == this.selected;
            int color = color(stroke.kind());
            drawLine(graphics, view, area, this.lines.get(i), 0.0, active ? 0xFFFFFFFF : 0xFF000000 | color);

            double radius = stroke.shape().width() / 2.0;
            drawLine(graphics, view, area, this.lines.get(i), radius, active ? 0xFFFFFFFF : 0xFF000000 | color);
            drawLine(graphics, view, area, this.lines.get(i), -radius, active ? 0xFFFFFFFF : 0xFF000000 | color);
        }

        if (!this.drawing.isEmpty()) {
            StrokeLine line = new StrokeLine(this.drawing);
            double radius = this.shapes.get(this.kind).width() / 2.0;
            drawLine(graphics, view, area, line, 0.0, 0xFFFFFFFF);
            drawLine(graphics, view, area, line, radius, 0xFF000000 | color(this.kind));
            drawLine(graphics, view, area, line, -radius, 0xFF000000 | color(this.kind));
        }

        graphics.disableScissor();
    }

    /** Draws dots along a line, or beside it. A single point becomes a circle. */
    private static void drawLine(GuiGraphics graphics, MapView view, Area area, StrokeLine line, double side, int color) {
        if (line.size() == 1) {
            int dots = side == 0.0 ? 1 : 40;

            for (int i = 0; i < dots; i++) {
                double angle = i * Math.TAU / dots;
                double radius = side * line.factor(0);
                dot(graphics, view, area, line.x(0) + Math.cos(angle) * radius, line.z(0) + Math.sin(angle) * radius, color);
            }

            return;
        }

        for (int i = 1; i < line.size(); i++) {
            double dx = line.x(i) - line.x(i - 1);
            double dz = line.z(i) - line.z(i - 1);
            double length = Math.hypot(dx, dz);

            if (length == 0.0) {
                continue;
            }

            int dots = Math.clamp((int) (length / view.blocksPerPixel() / DOTS), 1, 400);

            for (int j = 0; j < dots; j++) {
                double t = (double) j / dots;
                double offset = side * (line.factor(i - 1) + (line.factor(i) - line.factor(i - 1)) * t);
                dot(graphics, view, area, line.x(i - 1) + dx * t - dz / length * offset, line.z(i - 1) + dz * t + dx / length * offset, color);
            }
        }
    }

    private static void dot(GuiGraphics graphics, MapView view, Area area, double blockX, double blockZ, int color) {
        int x = area.x() + (int) Math.floor(view.pixelX(blockX, area.width()));
        int y = area.y() + (int) Math.floor(view.pixelY(blockZ, area.height()));

        if (area.contains(x, y)) {
            graphics.fill(x, y, x + 2, y + 2, color);
        }
    }

    private static int color(StrokeKind kind) {
        return switch (kind) {
            case LAND -> 0x8BD450;
            case HILLS -> 0xC8B040;
            case BIOME -> 0xE070E0;
            case SEA -> 0x40A0FF;
            case MOUNTAINS -> 0xFF8040;
            case CANYON -> 0xE04030;
            case RIVER -> 0x40E0FF;
            case STRUCTURE -> 0xFFE060;
        };
    }
}
