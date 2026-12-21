package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/** The skeleton of a mountain range: peaks along a line, and crests with a pass between every two of them. */
final class Range {
    /** How far a pass lies below the peaks next to it. */
    private static final double PASS = 0.34;

    private final List<Peak> peaks;

    private Range(List<Peak> peaks) {
        this.peaks = peaks;
    }

    /** One peak reaches the highest height and one the lowest, and the rest are somewhere in between. */
    static Range of(Stroke stroke, StrokeLine line, long seed) {
        SplittableRandom random = new SplittableRandom(seed);
        Stroke.Shape shape = stroke.shape();
        double spacing = Math.max(60.0, shape.width() * 0.42);
        double length = 0.0;

        for (int i = 1; i < line.size(); i++) {
            length += Math.hypot(line.x(i) - line.x(i - 1), line.z(i) - line.z(i - 1));
        }

        int count = Math.max(1, (int) Math.round(length / spacing) + 1);
        int highest = random.nextInt(count);
        List<Peak> peaks = new ArrayList<>();
        double walked = 0.0;
        int piece = 1;

        for (int i = 0; i < count; i++) {
            double target = count == 1 ? 0.0 : length * i / (count - 1);
            double x = line.x(0);
            double z = line.z(0);
            double factor = line.factor(0);

            while (piece < line.size()) {
                double dx = line.x(piece) - line.x(piece - 1);
                double dz = line.z(piece) - line.z(piece - 1);
                double part = Math.hypot(dx, dz);

                if (walked + part >= target - 1.0e-6 || piece == line.size() - 1) {
                    double t = part == 0.0 ? 0.0 : Math.clamp((target - walked) / part, 0.0, 1.0);
                    x = line.x(piece - 1) + dx * t;
                    z = line.z(piece - 1) + dz * t;
                    factor = Noise.lerp(line.factor(piece - 1), line.factor(piece), t);
                    break;
                }

                walked += part;
                piece++;
            }

            double wander = shape.width() * factor * 0.13;
            double height = i == highest ? shape.high()
                    : i == (highest + 1) % count ? shape.low()
                    : Noise.lerp(shape.low(), shape.high(), random.nextDouble());
            peaks.add(new Peak(x + random.nextDouble(-wander, wander), z + random.nextDouble(-wander, wander), height,
                    shape.width() * factor / 2.0));
        }

        return new Range(peaks);
    }

    /**
     * The height above the foot of the range.
     *
     * @param foot   the height that slopes come down to
     * @param rough  from 0 to 1, high on the crests of small ridges
     * @param result the height, and how close this is to the middle of the range from 0 to 1
     */
    void at(double x, double z, double foot, double rough, double[] result) {
        double best = 0.0;
        double closest = 0.0;

        for (int i = this.peaks.size() == 1 ? 0 : 1; i < this.peaks.size(); i++) {
            Peak from = this.peaks.get(Math.max(0, i - 1));
            Peak to = this.peaks.get(i);
            double dx = to.x - from.x;
            double dz = to.z - from.z;
            double length = dx * dx + dz * dz;
            double t = length == 0.0 ? 0.0 : Math.clamp(((x - from.x) * dx + (z - from.z) * dz) / length, 0.0, 1.0);
            double distance = Math.hypot(x - from.x - dx * t, z - from.z - dz * t);
            double reach = Noise.lerp(from.reach, to.reach, t);

            // Ridges stick out and gullies cut in, more and more further away from the crest.
            double part = distance / reach;
            double inside = 1.0 - part * (1.34 - 0.62 * rough);

            if (inside <= 0.0) {
                continue;
            }

            double pass = Math.sin(Math.PI * t);
            double crest = (Noise.lerp(from.height, to.height, t) - foot) * (1.0 - PASS * pass * pass);
            // Close to the crest the height is exact, so peaks are as high as asked for.
            double carved = Noise.lerp(1.0, 0.62 + 0.5 * rough, Noise.smooth(0.0, 0.22, part + 0.5 * pass * pass));
            best = Math.max(best, crest * Math.pow(inside, 1.3) * carved);
            closest = Math.max(closest, inside);
        }

        result[0] = best;
        result[1] = closest;
    }

    private record Peak(double x, double z, double height, double reach) {
    }
}
