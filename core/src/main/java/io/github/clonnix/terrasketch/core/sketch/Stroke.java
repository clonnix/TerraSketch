package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

/** One thing that was drawn on the map: points with straight lines between them. */
public record Stroke(StrokeKind kind, Shape shape, List<Point> points) {
    public static final double MIN_FACTOR = 0.1;
    public static final double MAX_FACTOR = 8.0;

    public Stroke {
        points = List.copyOf(points);

        if (points.isEmpty()) {
            throw new IllegalArgumentException("A stroke needs a point");
        }
    }

    public Stroke withShape(Shape shape) {
        return new Stroke(this.kind, shape, this.points);
    }

    public Stroke withPoint(int index, UnaryOperator<Point> change) {
        List<Point> changed = new ArrayList<>(this.points);
        changed.set(index, change.apply(changed.get(index)));
        return new Stroke(this.kind, this.shape, changed);
    }

    public Stroke withPoints(UnaryOperator<Point> change) {
        return new Stroke(this.kind, this.shape, this.points.stream().map(change).toList());
    }

    /** Adds a point behind the one at the index, or in front of all of them for -1. */
    public Stroke withInserted(int index, Point point) {
        List<Point> changed = new ArrayList<>(this.points);
        changed.add(index + 1, point);
        return new Stroke(this.kind, this.shape, changed);
    }

    /** The last point cannot be left out. */
    public Stroke withoutPoint(int index) {
        List<Point> changed = new ArrayList<>(this.points);
        changed.remove(index);
        return new Stroke(this.kind, this.shape, changed);
    }

    public Stroke moved(double x, double z) {
        return this.withPoints(point -> point.at(point.x + x, point.z + z));
    }

    /**
     * @param widthFactor multiplies the width of the stroke at this point
     * @param height      how high the ground is here, or the bottom of water
     * @param heightOff   how many blocks higher or lower is fine too
     * @param placeOff    how many blocks away is fine too
     */
    public record Point(double x, double z, double widthFactor, int height, Strictness strictness, int heightOff, int placeOff) {
        public Point(double x, double z, int height, Strictness strictness) {
            this(x, z, 1.0, height, strictness, strictness.heightOff(), strictness.placeOff());
        }

        public Point at(double x, double z) {
            return new Point(x, z, this.widthFactor, this.height, this.strictness, this.heightOff, this.placeOff);
        }

        public Point withHeight(int height) {
            return new Point(this.x, this.z, this.widthFactor, height, this.strictness, this.heightOff, this.placeOff);
        }

        public Point withWidthFactor(double factor) {
            return new Point(this.x, this.z, Math.clamp(factor, MIN_FACTOR, MAX_FACTOR), this.height, this.strictness, this.heightOff, this.placeOff);
        }

        /** Also sets how far it may be off to what is usual for it. */
        public Point withStrictness(Strictness strictness) {
            return new Point(this.x, this.z, this.widthFactor, this.height, strictness, strictness.heightOff(), strictness.placeOff());
        }

        public Point withHeightOff(int blocks) {
            return new Point(this.x, this.z, this.widthFactor, this.height, this.strictness, blocks, this.placeOff);
        }

        public Point withPlaceOff(int blocks) {
            return new Point(this.x, this.z, this.widthFactor, this.height, this.strictness, this.heightOff, blocks);
        }

        /** As strict as the other point. */
        public Point strictLike(Point other) {
            return new Point(this.x, this.z, this.widthFactor, this.height, other.strictness, other.heightOff, other.placeOff);
        }
    }

    /**
     * @param width     how wide it is in blocks, for a river the water and for a canyon the floor
     * @param edge      how wide the banks of a river or the walls of a canyon are
     * @param depth     how far the floor of a canyon is below its rim
     * @param steepness from 0, when it does not matter, to 100 for cliffs
     * @param id        the id of a biome, or of a structure for {@link StrokeKind#STRUCTURE}, or null if it does not matter
     * @param line      what is asked of everything between the points
     */
    public record Shape(double width, double edge, int depth, int steepness, String id, LineRule line) {
        public Shape(double width, double edge, int depth, int steepness, String id) {
            this(width, edge, depth, steepness, id, LineRule.LOOSE);
        }

        public Shape withWidth(double width) {
            return new Shape(width, this.edge, this.depth, this.steepness, this.id, this.line);
        }

        public Shape withEdge(double edge) {
            return new Shape(this.width, edge, this.depth, this.steepness, this.id, this.line);
        }

        public Shape withDepth(int depth) {
            return new Shape(this.width, this.edge, depth, this.steepness, this.id, this.line);
        }

        public Shape withSteepness(int steepness) {
            return new Shape(this.width, this.edge, this.depth, steepness, this.id, this.line);
        }

        public Shape withId(String id) {
            return new Shape(this.width, this.edge, this.depth, this.steepness, id, this.line);
        }

        public Shape withLine(LineRule line) {
            return new Shape(this.width, this.edge, this.depth, this.steepness, this.id, line);
        }
    }
}
