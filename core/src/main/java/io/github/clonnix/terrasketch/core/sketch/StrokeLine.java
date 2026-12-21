package io.github.clonnix.terrasketch.core.sketch;

import java.util.List;

/** The smooth curve through the points of a stroke, as short straight pieces. */
public final class StrokeLine {
    private static final int PIECES = 5;

    private final double[] x;
    private final double[] z;
    private final double[] factor;

    public StrokeLine(List<Stroke.Point> points) {
        int count = points.size();
        int length = (count - 1) * PIECES + 1;
        this.x = new double[length];
        this.z = new double[length];
        this.factor = new double[length];

        for (int i = 0; i < length; i++) {
            int index = Math.min(i / PIECES, Math.max(0, count - 2));
            double t = count == 1 ? 0.0 : (double) (i - index * PIECES) / PIECES;
            Stroke.Point before = points.get(Math.max(0, index - 1));
            Stroke.Point from = points.get(index);
            Stroke.Point to = points.get(Math.min(count - 1, index + 1));
            Stroke.Point after = points.get(Math.min(count - 1, index + 2));
            this.x[i] = curve(before.x(), from.x(), to.x(), after.x(), t);
            this.z[i] = curve(before.z(), from.z(), to.z(), after.z(), t);
            this.factor[i] = Noise.lerp(from.widthFactor(), to.widthFactor(), t * t * (3.0 - 2.0 * t));
        }
    }

    private static double curve(double before, double from, double to, double after, double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        return from + 0.5 * ((to - before) * (t3 - 2.0 * t2 + t) + (after - from) * (t3 - t2)) + (to - from) * (3.0 * t2 - 2.0 * t3);
    }

    public int size() {
        return this.x.length;
    }

    public double x(int index) {
        return this.x[index];
    }

    public double z(int index) {
        return this.z[index];
    }

    /** How much wider the stroke is here than its normal width. */
    public double factor(int index) {
        return this.factor[index];
    }

    /**
     * Finds the closest part of the line, with the width worked in, so the result never jumps between two parts of the
     * same line.
     *
     * @param radius half of the normal width
     * @return blocks from the edge of the stroke, negative inside of it
     */
    double edgeDistance(double x, double z, double radius, double[] factorOut) {
        double best = Double.MAX_VALUE;

        for (int i = this.x.length == 1 ? 0 : 1; i < this.x.length; i++) {
            int previous = Math.max(0, i - 1);
            double dx = this.x[i] - this.x[previous];
            double dz = this.z[i] - this.z[previous];
            double length = dx * dx + dz * dz;
            double t = length == 0.0 ? 0.0
                    : Math.clamp(((x - this.x[previous]) * dx + (z - this.z[previous]) * dz) / length, 0.0, 1.0);
            double offsetX = x - this.x[previous] - dx * t;
            double offsetZ = z - this.z[previous] - dz * t;
            double factor = Noise.lerp(this.factor[previous], this.factor[i], t);
            double distance = Math.sqrt(offsetX * offsetX + offsetZ * offsetZ) - radius * factor;

            if (distance < best) {
                best = distance;
                factorOut[0] = factor;
            }
        }

        return best;
    }

    /** Blocks from the edge of a stroke with this width, negative inside of it. */
    public double edgeDistance(double x, double z, double radius) {
        return this.edgeDistance(x, z, radius, new double[1]);
    }

    /** The distance to the middle of the line where the normal width would reach the same edge. */
    double scaledDistance(double x, double z) {
        double best = Double.MAX_VALUE;

        for (int i = this.x.length == 1 ? 0 : 1; i < this.x.length; i++) {
            int previous = Math.max(0, i - 1);
            double dx = this.x[i] - this.x[previous];
            double dz = this.z[i] - this.z[previous];
            double length = dx * dx + dz * dz;
            double t = length == 0.0 ? 0.0
                    : Math.clamp(((x - this.x[previous]) * dx + (z - this.z[previous]) * dz) / length, 0.0, 1.0);
            double offsetX = x - this.x[previous] - dx * t;
            double offsetZ = z - this.z[previous] - dz * t;
            best = Math.min(best, Math.sqrt(offsetX * offsetX + offsetZ * offsetZ) / Noise.lerp(this.factor[previous], this.factor[i], t));
        }

        return best;
    }

    double widestFactor() {
        double widest = 0.0;

        for (double value : this.factor) {
            widest = Math.max(widest, value);
        }

        return widest;
    }
}
