package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayList;
import java.util.List;

/** One thing that was drawn on the map. */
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

    public Stroke moved(double x, double z) {
        return new Stroke(this.kind, this.shape, this.points.stream()
                .map(point -> new Point(point.x + x, point.z + z, point.widthFactor)).toList());
    }

    /** Makes the stroke wider or narrower around one place. Points further along the line change less. */
    public Stroke widened(double x, double z, double factor) {
        int nearest = 0;

        for (int i = 1; i < this.points.size(); i++) {
            if (this.points.get(i).distance(x, z) < this.points.get(nearest).distance(x, z)) {
                nearest = i;
            }
        }

        List<Point> changed = new ArrayList<>(this.points);

        for (int i = Math.max(0, nearest - 1); i <= Math.min(changed.size() - 1, nearest + 1); i++) {
            Point point = changed.get(i);
            double applied = i == nearest ? factor : Math.sqrt(factor);
            changed.set(i, new Point(point.x, point.z, Math.clamp(point.widthFactor * applied, MIN_FACTOR, MAX_FACTOR)));
        }

        return new Stroke(this.kind, this.shape, changed);
    }

    /** @param widthFactor multiplies the width of the stroke at this point */
    public record Point(double x, double z, double widthFactor) {
        double distance(double x, double z) {
            return Math.hypot(this.x - x, this.z - z);
        }
    }

    /**
     * @param width how wide it is in blocks, for a river the water and for a canyon the floor
     * @param edge  how many blocks it takes to blend in: the banks of a river, or the walls of a canyon
     * @param low   the lowest height: of peaks, of the floor of a canyon, or of the bottom of water
     * @param high  the highest height, or the rim of a canyon
     * @param biome the id of a biome, or null to let the world decide
     */
    public record Shape(double width, double edge, int low, int high, String biome) {
        public Shape withWidth(double width) {
            return new Shape(width, this.edge, this.low, this.high, this.biome);
        }

        public Shape withEdge(double edge) {
            return new Shape(this.width, edge, this.low, this.high, this.biome);
        }

        public Shape withLow(int low) {
            return new Shape(this.width, this.edge, low, Math.max(low, this.high), this.biome);
        }

        public Shape withHigh(int high) {
            return new Shape(this.width, this.edge, Math.min(this.low, high), high, this.biome);
        }

        public Shape raised(int blocks) {
            return new Shape(this.width, this.edge, this.low + blocks, this.high + blocks, this.biome);
        }

        public Shape withBiome(String biome) {
            return new Shape(this.width, this.edge, this.low, this.high, biome);
        }
    }
}
