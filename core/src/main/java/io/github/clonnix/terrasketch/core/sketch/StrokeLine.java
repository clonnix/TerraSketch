package io.github.clonnix.terrasketch.core.sketch;

import java.util.List;

/** The straight lines between the points of a stroke. Places on it are counted in points, so 1.5 is halfway the second line. */
public final class StrokeLine {
    private final List<Stroke.Point> points;

    public StrokeLine(List<Stroke.Point> points) {
        this.points = List.copyOf(points);
    }

    /** The place of the last point. */
    public double end() {
        return this.points.size() - 1;
    }

    /** Where it is, how wide and how high it should be at a place on the line. */
    public Stroke.Point at(double place) {
        int index = Math.clamp((int) place, 0, Math.max(0, this.points.size() - 2));
        Stroke.Point from = this.points.get(index);
        Stroke.Point to = this.points.get(Math.min(index + 1, this.points.size() - 1));
        double t = Math.clamp(place - index, 0.0, 1.0);
        return new Stroke.Point(lerp(from.x(), to.x(), t), lerp(from.z(), to.z(), t), lerp(from.widthFactor(), to.widthFactor(), t),
                (int) Math.round(lerp(from.height(), to.height(), t)), t < 0.5 ? from.strictness() : to.strictness(),
                (int) Math.round(lerp(from.heightOff(), to.heightOff(), t)), (int) Math.round(lerp(from.placeOff(), to.placeOff(), t)));
    }

    /** The direction to the side of the line, one block long. */
    public double[] side(double place) {
        Stroke.Point before = this.at(place - 0.05);
        Stroke.Point after = this.at(place + 0.05);
        double dx = after.x() - before.x();
        double dz = after.z() - before.z();
        double length = Math.hypot(dx, dz);
        return length == 0.0 ? new double[]{1.0, 0.0} : new double[]{-dz / length, dx / length};
    }

    /** The place on the line that is closest. */
    public double nearest(double x, double z) {
        double best = 0.0;
        double closest = Double.MAX_VALUE;

        for (int i = 0; i < Math.max(1, this.points.size() - 1); i++) {
            Stroke.Point from = this.points.get(i);
            Stroke.Point to = this.points.get(Math.min(i + 1, this.points.size() - 1));
            double dx = to.x() - from.x();
            double dz = to.z() - from.z();
            double length = dx * dx + dz * dz;
            double t = length == 0.0 ? 0.0 : Math.clamp(((x - from.x()) * dx + (z - from.z()) * dz) / length, 0.0, 1.0);
            double distance = Math.hypot(x - from.x() - dx * t, z - from.z() - dz * t);

            if (distance < closest) {
                closest = distance;
                best = i + t;
            }
        }

        return best;
    }

    public double distance(double x, double z) {
        Stroke.Point point = this.at(this.nearest(x, z));
        return Math.hypot(point.x() - x, point.z() - z);
    }

    /** How many blocks it is from the start to every point, along the line. */
    public double[] lengths() {
        double[] lengths = new double[this.points.size()];

        for (int i = 1; i < lengths.length; i++) {
            lengths[i] = lengths[i - 1] + Math.hypot(this.points.get(i).x() - this.points.get(i - 1).x(), this.points.get(i).z() - this.points.get(i - 1).z());
        }

        return lengths;
    }

    /** Places that are all equally many blocks apart, from the start to the end. */
    public double[] evenly(int count) {
        double[] lengths = this.lengths();
        double[] places = new double[count];
        int index = 0;

        for (int i = 0; i < count; i++) {
            double wanted = lengths[lengths.length - 1] * i / (count - 1);

            while (index < lengths.length - 2 && lengths[index + 1] < wanted) {
                index++;
            }

            double length = lengths[Math.min(index + 1, lengths.length - 1)] - lengths[index];
            places[i] = length == 0.0 ? index : index + Math.min(1.0, (wanted - lengths[index]) / length);
        }

        return places;
    }

    /**
     * Places along a line that has to be right everywhere, each in the middle of an equally long part.
     *
     * @param distance about how many blocks are between them
     */
    double[] everywhere(double distance, int most) {
        double[] lengths = this.lengths();
        int count = Math.clamp(Math.round(lengths[lengths.length - 1] / distance), 1, most);
        double[] all = this.evenly(count * 2 + 1);
        double[] places = new double[count];

        for (int i = 0; i < count; i++) {
            places[i] = all[i * 2 + 1];
        }

        return places;
    }

    private static double lerp(double from, double to, double amount) {
        return from + (to - from) * amount;
    }
}
