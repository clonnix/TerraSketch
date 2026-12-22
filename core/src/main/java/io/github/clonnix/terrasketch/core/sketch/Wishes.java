package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Compares worlds with a sketch. Every stroke is checked in cross-sections: whether it has the right height in the
 * middle, whether it is as wide as it was drawn, and whether it ends where the stroke ends.
 */
final class Wishes {
    private static final int SECTIONS = 10;
    /** Natural rivers wind, so water this close to the line still counts. */
    private static final double RIVER_TOLERANCE = 24.0;

    private final List<Section> sections = new ArrayList<>();
    private final int seaLevel;

    Wishes(Sketch sketch, int seaLevel) {
        this.seaLevel = seaLevel;

        for (Stroke stroke : sketch.strokes()) {
            StrokeLine line = new StrokeLine(stroke.points());
            int count = line.size() == 1 ? 1 : SECTIONS;

            for (int i = 0; i < count; i++) {
                double position = count == 1 ? 0.0 : (double) i / (count - 1) * (line.size() - 1);
                int index = (int) Math.round(position);
                int before = Math.max(0, index - 1);
                int after = Math.min(line.size() - 1, index + 1);
                double dx = line.x(after) - line.x(before);
                double dz = line.z(after) - line.z(before);
                double length = Math.hypot(dx, dz);
                this.sections.add(new Section(stroke, line.x(index), line.z(index),
                        length == 0.0 ? 1.0 : -dz / length, length == 0.0 ? 0.0 : dx / length,
                        stroke.shape().width() * line.factor(index) / 2.0, 1.0 / count / sketch.strokes().size(), i));
            }
        }

        // Every stroke gets a turn early on, so worlds that are bad at one of them are dropped quickly.
        this.sections.sort(Comparator.comparingInt(section -> section.number * 7 % SECTIONS));
    }

    /**
     * @param needed    stops early once this score cannot be reached any more
     * @param confirmed whether to make sure that structures really are there, which takes much longer than all the rest
     * @return from 0 for nothing alike to 1 for everything as drawn
     */
    double score(SeedSearch.World world, int moveX, int moveZ, double needed, boolean confirmed) {
        double score = 0.0;
        double left = 1.0;

        for (Section section : this.sections) {
            score += this.rate(section, world, moveX, moveZ, confirmed) * section.weight;
            left -= section.weight;

            if (score + left <= needed) {
                return score;
            }
        }

        return Math.min(1.0, score);
    }

    private double rate(Section section, SeedSearch.World world, int moveX, int moveZ, boolean confirmed) {
        Stroke.Shape shape = section.stroke.shape();
        double x = section.x + moveX;
        double z = section.z + moveZ;

        return switch (section.stroke.kind()) {
            case STRUCTURE -> shape.id() == null ? 0.0
                    : near(world.structureDistance(shape.id(), (int) x, (int) z, section.radius * 2.0, confirmed), section.radius);
            case BIOME -> this.across(section, moveX, moveZ, 0.7, (px, pz) -> sameBiome(shape, world, px, pz));
            case RIVER -> this.withBiome(section, world, x, z, this.river(section, world, moveX, moveZ));
            case CANYON -> this.withBiome(section, world, x, z, this.canyon(section, world, moveX, moveZ));
            case MOUNTAINS -> this.withBiome(section, world, x, z, this.mountains(section, world, moveX, moveZ));
            case HILLS, LAND, SEA -> this.withBiome(section, world, x, z, this.across(section, moveX, moveZ, 0.7,
                    (px, pz) -> between(world.height(px, pz), shape.low(), shape.high(), 25.0)));
        };
    }

    private double withBiome(Section section, SeedSearch.World world, double x, double z, double ground) {
        return section.stroke.shape().id() == null ? ground
                : ground * 0.7 + sameBiome(section.stroke.shape(), world, (int) x, (int) z) * 0.3;
    }

    private double mountains(Section section, SeedSearch.World world, int moveX, int moveZ) {
        Stroke.Shape shape = section.stroke.shape();
        double fade = Math.max(20.0, (shape.low() - this.seaLevel) * 0.6);
        double middle = between(section.height(world, moveX, moveZ, 0.0), shape.low(), shape.high(), fade);
        double slope = this.seaLevel + (shape.low() - this.seaLevel) * 0.35;
        double sides = 0.0;
        double outside = 0.0;

        for (int side = -1; side <= 1; side += 2) {
            sides += atLeast(section.height(world, moveX, moveZ, side * section.radius * 0.5), slope, fade) / 2.0;
            outside += atMost(section.height(world, moveX, moveZ, side * section.radius * 1.35), shape.low(), fade) / 2.0;
        }

        return middle * 0.55 + sides * 0.25 + outside * 0.2 * middle;
    }

    private double river(Section section, SeedSearch.World world, int moveX, int moveZ) {
        Stroke.Shape shape = section.stroke.shape();
        double reach = Math.max(section.radius, RIVER_TOLERANCE);
        int lowest = Integer.MAX_VALUE;

        for (int i = 0; i < 5; i++) {
            // From the middle to the outside, because the middle is the most likely.
            double offset = (i + 1) / 2 * (i % 2 == 0 ? 0.5 : -0.5) * reach;
            lowest = Math.min(lowest, section.height(world, moveX, moveZ, offset));
        }

        double water = lowest < this.seaLevel - 1
                ? 0.7 + 0.3 * between(lowest, shape.low(), shape.high(), 15.0)
                : 0.5 * Math.clamp(1.0 - (lowest - this.seaLevel) / 30.0, 0.0, 1.0);
        double banks = 0.0;

        for (int side = -1; side <= 1; side += 2) {
            int bank = section.height(world, moveX, moveZ, side * (reach + shape.edge()));
            banks += bank >= this.seaLevel - 1 ? 0.5 : 0.0;
        }

        // Banks alone are worth nothing: that would make every meadow look like a river.
        return water * (0.65 + 0.35 * banks);
    }

    private double canyon(Section section, SeedSearch.World world, int moveX, int moveZ) {
        Stroke.Shape shape = section.stroke.shape();
        int floor = section.height(world, moveX, moveZ, 0.0);
        double depth = Math.max(10.0, shape.high() - shape.low());
        double level = between(floor, shape.low(), shape.low() + depth * 0.2, depth * 0.5);
        double walls = 0.0;

        for (int side = -1; side <= 1; side += 2) {
            int rim = section.height(world, moveX, moveZ, side * (section.radius + shape.edge()));
            walls += Math.clamp((rim - floor) / (depth * 0.8), 0.0, 1.0) / 2.0;
        }

        return walls * (0.7 + 0.3 * level);
    }

    /** The middle and two places near the edge, which only match when the whole width is right. */
    private double across(Section section, int moveX, int moveZ, double part, Check check) {
        double sum = 0.0;
        // A single round spot has no direction, so it is checked in four.
        boolean spot = section.stroke.points().size() == 1;

        for (int i = 0; i < (spot ? 5 : 3); i++) {
            double offset = i == 0 ? 0.0 : (i % 2 == 0 ? part : -part) * section.radius;
            double along = i > 2 ? offset : 0.0;
            double sideways = i > 2 ? 0.0 : offset;
            sum += check.at((int) (section.x + moveX + section.sideX * sideways - section.sideZ * along),
                    (int) (section.z + moveZ + section.sideZ * sideways + section.sideX * along));
        }

        return sum / (spot ? 5 : 3);
    }

    private static double sameBiome(Stroke.Shape shape, SeedSearch.World world, int x, int z) {
        return shape.id() == null || shape.id().equals(world.biome(x, world.height(x, z), z)) ? 1.0 : 0.0;
    }

    static double near(double distance, double radius) {
        return Math.clamp(2.0 - distance / Math.max(1.0, radius), 0.0, 1.0);
    }

    static double between(double height, double low, double high, double fade) {
        return Math.min(atLeast(height, low, fade), atMost(height, high, fade));
    }

    private static double atLeast(double height, double low, double fade) {
        return Math.clamp(1.0 - (low - height) / fade, 0.0, 1.0);
    }

    private static double atMost(double height, double high, double fade) {
        return Math.clamp(1.0 - (height - high) / fade, 0.0, 1.0);
    }

    @FunctionalInterface
    private interface Check {
        double at(int x, int z);
    }

    /** A cut straight across a stroke. The side is the direction of the cut. */
    private record Section(Stroke stroke, double x, double z, double sideX, double sideZ, double radius, double weight, int number) {
        private int height(SeedSearch.World world, int moveX, int moveZ, double offset) {
            return world.height((int) (this.x + moveX + this.sideX * offset), (int) (this.z + moveZ + this.sideZ * offset));
        }
    }
}
