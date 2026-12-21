package io.github.clonnix.terrasketch.core.sketch;

/** The area that a stroke can change. */
public record Bounds(double minX, double minZ, double maxX, double maxZ) {
    public static Bounds of(Stroke stroke) {
        StrokeLine line = new StrokeLine(stroke.points());
        // Edges wander a little, and mountains reach a bit beyond their width.
        double reach = stroke.shape().width() * line.widestFactor() * 0.75 + stroke.shape().edge() * 2.5 + 250.0;
        double minX = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;

        for (int i = 0; i < line.size(); i++) {
            minX = Math.min(minX, line.x(i) - reach);
            minZ = Math.min(minZ, line.z(i) - reach);
            maxX = Math.max(maxX, line.x(i) + reach);
            maxZ = Math.max(maxZ, line.z(i) + reach);
        }

        return new Bounds(minX, minZ, maxX, maxZ);
    }

    public boolean contains(double x, double z) {
        return x >= this.minX && z >= this.minZ && x <= this.maxX && z <= this.maxZ;
    }

    public boolean touches(double otherMinX, double otherMinZ, double otherMaxX, double otherMaxZ) {
        return otherMinX <= this.maxX && otherMinZ <= this.maxZ && otherMaxX >= this.minX && otherMaxZ >= this.minZ;
    }
}
