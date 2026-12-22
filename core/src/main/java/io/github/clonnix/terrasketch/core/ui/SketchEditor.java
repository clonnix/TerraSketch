package io.github.clonnix.terrasketch.core.ui;

import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
import io.github.clonnix.terrasketch.core.sketch.StrokeLine;
import io.github.clonnix.terrasketch.core.sketch.Strictness;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** The drawing: what is in it, what is selected, and how the mouse changes it. */
public final class SketchEditor {
    static final int NONE = -1;
    private static final String USUAL_STRUCTURE = "minecraft:village_plains";
    /** The height of most land in a vanilla world, which the standard heights are made for. */
    private static final int USUAL_LAND = 75;
    private static final int MAX_UNDO = 100;
    /** All in pixels: how close a click has to be, and how exactly a line that was drawn by hand is followed. */
    private static final double REACH = 16.0;
    private static final double SPACING = 5.0;
    private static final double TOLERANCE = 9.0;
    private static final double CLICK = 6.0;

    private final Map<StrokeKind, Stroke.Shape> shapes = new EnumMap<>(StrokeKind.class);
    private final Map<StrokeKind, Integer> heights = new EnumMap<>(StrokeKind.class);
    private final Deque<Sketch> undo = new ArrayDeque<>();
    private final Deque<Sketch> redo = new ArrayDeque<>();
    private final List<double[]> trail = new ArrayList<>();

    private Sketch sketch;
    private boolean started;
    /** Null while the tool for selecting is active. */
    private StrokeKind tool = StrokeKind.MOUNTAINS;
    private int stroke = NONE;
    private int point = NONE;
    /** Whether the next click adds a point to the selected stroke. */
    private boolean extending;
    private boolean movingPoint;
    private boolean changing;

    public SketchEditor(Sketch sketch) {
        this.sketch = sketch;

        for (StrokeKind kind : StrokeKind.values()) {
            this.shapes.put(kind, kind.standard());
            this.heights.put(kind, kind.standardHeight());
        }

        this.shapes.computeIfPresent(StrokeKind.STRUCTURE, (kind, shape) -> shape.withId(USUAL_STRUCTURE));
    }

    /** Makes new points start with heights that fit the world. Only the first call does something. */
    public void startWith(int landHeight) {
        if (!this.started) {
            this.started = true;
            int raise = landHeight - USUAL_LAND;

            if (raise > 20) {
                for (StrokeKind kind : new StrokeKind[]{StrokeKind.MOUNTAINS, StrokeKind.HILLS, StrokeKind.LAND, StrokeKind.CANYON}) {
                    this.heights.merge(kind, raise, Integer::sum);
                }
            }
        }
    }

    public boolean isStarted() {
        return this.started;
    }

    public Sketch sketch() {
        return this.sketch;
    }

    public StrokeKind tool() {
        return this.tool;
    }

    public void choose(StrokeKind tool) {
        this.tool = tool;
        this.extending = false;

        if (tool != null) {
            this.select(NONE, NONE);
        }
    }

    public boolean isExtending() {
        return this.extending;
    }

    /** The next click starts something new. */
    public void finishStroke() {
        this.extending = false;
        this.select(NONE, NONE);
    }

    public int selectedStroke() {
        return this.stroke;
    }

    public int selectedPoint() {
        return this.point;
    }

    public Stroke stroke() {
        return this.stroke == NONE ? null : this.sketch.strokes().get(this.stroke);
    }

    public Stroke.Point point() {
        return this.point == NONE ? null : this.stroke().points().get(this.point);
    }

    public void select(int stroke, int point) {
        if (stroke != this.stroke) {
            this.extending = false;
        }

        this.stroke = stroke;
        this.point = point;
    }

    /** The kind that the settings belong to: the selected stroke, or else what is drawn next. */
    StrokeKind kind() {
        return this.stroke != NONE ? this.stroke().kind() : this.tool;
    }

    Stroke.Shape shape() {
        return this.stroke != NONE ? this.stroke().shape() : this.shapes.get(this.tool);
    }

    /** Changes the selected stroke, and what new strokes of its kind start with. */
    public void changeShape(UnaryOperator<Stroke.Shape> change) {
        Stroke.Shape shape = change.apply(this.shape());
        this.shapes.put(this.kind(), shape);

        if (this.stroke != NONE) {
            this.change(this.sketch.replaced(this.stroke, this.stroke().withShape(shape)));
        }
    }

    public void changePoint(UnaryOperator<Stroke.Point> change) {
        if (this.point != NONE) {
            this.change(this.sketch.replaced(this.stroke, this.stroke().withPoint(this.point, change)));
            this.heights.put(this.stroke().kind(), this.point().height());
        }
    }

    /** Makes all points of the stroke as strict as the selected one. */
    void useForAll() {
        Stroke.Point like = this.point();

        if (like != null) {
            this.change(this.sketch.replaced(this.stroke, this.stroke().withPoints(point -> point.strictLike(like))));
        }
    }

    /** Dragging a slider or a point is one step to undo, not a hundred. */
    private void change(Sketch next) {
        if (!this.changing) {
            this.remember();
            this.changing = true;
        }

        this.sketch = next;
    }

    /** To be called when the mouse is let go. */
    public void endChange() {
        this.changing = false;
    }

    public void deleteSelected() {
        if (this.stroke == NONE) {
            return;
        }

        if (this.point == NONE || this.stroke().points().size() == 1) {
            this.deleteStroke(this.stroke);
            return;
        }

        this.remember();
        this.sketch = this.sketch.replaced(this.stroke, this.stroke().withoutPoint(this.point));
        this.point = Math.max(0, this.point - 1);
    }

    void deleteStroke(int index) {
        this.remember();
        this.finishStroke();
        this.sketch = this.sketch.without(index);
    }

    public boolean canUndo() {
        return !this.undo.isEmpty();
    }

    boolean canRedo() {
        return !this.redo.isEmpty();
    }

    public void undo() {
        this.step(this.undo, this.redo);
    }

    public void redo() {
        this.step(this.redo, this.undo);
    }

    private void step(Deque<Sketch> from, Deque<Sketch> to) {
        if (!from.isEmpty()) {
            to.push(this.sketch);
            this.sketch = from.pop();
            this.finishStroke();
        }
    }

    private void remember() {
        this.undo.push(this.sketch);
        this.redo.clear();

        if (this.undo.size() > MAX_UNDO) {
            this.undo.removeLast();
        }
    }

    /** Moves everything to where it was found. */
    public void move(double x, double z) {
        this.remember();
        this.sketch = this.sketch.moved(x, z);
    }

    /** @return whether the editor does something with it, or else the map can be moved */
    boolean press(double x, double z, double blocksPerPixel) {
        this.trail.clear();
        int[] hit = this.findPoint(x, z, blocksPerPixel);

        if (hit != null) {
            this.select(hit[0], hit[1]);
            this.movingPoint = true;
            this.trail.add(new double[]{x, z});
            return true;
        }

        if (this.tool == null) {
            int line = this.findLine(x, z, blocksPerPixel);
            this.select(line, line == NONE ? NONE : (int) Math.round(new StrokeLine(this.sketch.strokes().get(line).points()).nearest(x, z)));
            return line != NONE;
        }

        this.trail.add(new double[]{x, z});
        return true;
    }

    void drag(double x, double z, double blocksPerPixel) {
        if (this.trail.isEmpty()) {
            return;
        }

        double[] last = this.trail.getLast();
        double distance = Math.hypot(last[0] - x, last[1] - z);

        if (this.movingPoint) {
            // A click that shakes a little should not move anything.
            if (this.changing || distance > CLICK * blocksPerPixel) {
                this.change(this.sketch.replaced(this.stroke, this.stroke().withPoint(this.point, point -> point.at(x, z))));
            }
        } else if (distance >= SPACING * blocksPerPixel) {
            this.trail.add(new double[]{x, z});
        }
    }

    void release(double blocksPerPixel) {
        boolean moving = this.movingPoint;
        this.movingPoint = false;
        this.endChange();

        if (moving || this.trail.isEmpty()) {
            this.trail.clear();
            return;
        }

        List<double[]> places = simplify(this.trail, TOLERANCE * blocksPerPixel);
        this.trail.clear();
        this.add(places, blocksPerPixel);
    }

    private void add(List<double[]> places, double blocksPerPixel) {
        double[] first = places.getFirst();
        this.remember();

        if (this.stroke != NONE && this.extending && this.stroke().kind() == this.tool) {
            Stroke stroke = this.stroke();
            int index = this.point;

            for (double[] place : places) {
                stroke = stroke.withInserted(index, stroke.points().get(index).at(place[0], place[1]));
                index++;
            }

            this.sketch = this.sketch.replaced(this.stroke, stroke);
            this.point = index;
            return;
        }

        int line = this.findLine(first[0], first[1], blocksPerPixel);

        if (places.size() == 1 && line != NONE && this.sketch.strokes().get(line).kind() == this.tool) {
            // A click on a line puts a point in between.
            Stroke stroke = this.sketch.strokes().get(line);
            StrokeLine path = new StrokeLine(stroke.points());
            double place = path.nearest(first[0], first[1]);
            this.sketch = this.sketch.replaced(line, stroke.withInserted((int) place, path.at(place).withWidthFactor(path.at(place).widthFactor())));
            this.select(line, (int) place + 1);
            return;
        }

        int height = this.heights.get(this.tool);
        this.sketch = this.sketch.with(new Stroke(this.tool, this.shapes.get(this.tool),
                places.stream().map(place -> new Stroke.Point(place[0], place[1], height, Strictness.CLOSE)).toList()));
        this.select(this.sketch.strokes().size() - 1, places.size() - 1);
        this.extending = this.tool != StrokeKind.STRUCTURE;
    }

    /** The line that is being drawn by hand right now. */
    List<double[]> trail() {
        return this.movingPoint ? List.of() : this.trail;
    }

    private int[] findPoint(double x, double z, double blocksPerPixel) {
        int[] best = null;
        double closest = REACH * blocksPerPixel;

        for (int i = 0; i < this.sketch.strokes().size(); i++) {
            List<Stroke.Point> points = this.sketch.strokes().get(i).points();

            for (int j = 0; j < points.size(); j++) {
                double distance = Math.hypot(points.get(j).x() - x, points.get(j).z() - z);

                if (distance < closest) {
                    closest = distance;
                    best = new int[]{i, j};
                }
            }
        }

        return best;
    }

    private int findLine(double x, double z, double blocksPerPixel) {
        int best = NONE;
        double closest = REACH * 0.7 * blocksPerPixel;

        for (int i = 0; i < this.sketch.strokes().size(); i++) {
            double distance = new StrokeLine(this.sketch.strokes().get(i).points()).distance(x, z);

            if (distance < closest) {
                closest = distance;
                best = i;
            }
        }

        return best;
    }

    /** Leaves out places that lie on the line between their neighbors. */
    private static List<double[]> simplify(List<double[]> places, double tolerance) {
        double[] first = places.getFirst();
        double[] last = places.getLast();

        if (places.size() < 3) {
            return places.size() == 2 && Math.hypot(first[0] - last[0], first[1] - last[1]) > tolerance ? List.copyOf(places) : List.of(first);
        }

        StrokeLine straight = new StrokeLine(List.of(new Stroke.Point(first[0], first[1], 0, Strictness.CLOSE), new Stroke.Point(last[0], last[1], 0, Strictness.CLOSE)));
        int farthest = 0;
        double distance = 0.0;

        for (int i = 1; i < places.size() - 1; i++) {
            double away = straight.distance(places.get(i)[0], places.get(i)[1]);

            if (away > distance) {
                distance = away;
                farthest = i;
            }
        }

        if (distance <= tolerance) {
            return Math.hypot(first[0] - last[0], first[1] - last[1]) > tolerance ? List.of(first, last) : List.of(first);
        }

        List<double[]> result = new ArrayList<>(simplify(places.subList(0, farthest + 1), tolerance));
        result.removeLast();
        result.addAll(simplify(places.subList(farthest, places.size()), tolerance));
        return result;
    }
}
