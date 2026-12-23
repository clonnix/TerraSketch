package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Compares worlds with a sketch. The points matter most, and strict ones can rule a world out. The lines between them
 * are checked in cross-sections: whether they follow the height, and whether they are as wide as they were drawn.
 */
final class Wishes {
    /** A world that misses a strict point. */
    static final double RULED_OUT = -1.0;

    /** Every so many blocks along a line that has to be right everywhere, up to this many times. */
    private static final double LINE_SPACING = 80.0;
    private static final int MOST_LINE_PLACES = 32;
    /** One in this many places may miss it. Even the longest mountain range has a pass. */
    static final int GAPS = 10;
    /** Lines may always be this far off, because nothing natural is perfectly straight. */
    private static final double SMALLEST_REACH = 100.0;
    private static final double[] SIDEWAYS = {0.0, 0.5, -0.5, 1.0, -1.0};
    private static final int SECTIONS = 8;
    private static final int PROFILE = 120;
    /** Natural rivers wind, so water this close to the line still counts. */
    private static final double RIVER_TOLERANCE = 24.0;
    /** Where to look around a point, as parts of how far it may be off. */
    private static final double[][] AROUND = around();
    private static final double FADE = 60.0;

    private final List<Dot> dots = new ArrayList<>();
    private final List<Dot> places = new ArrayList<>();
    private final List<Section> sections = new ArrayList<>();
    private final int strokes;
    private final int seaLevel;

    Wishes(Sketch sketch, int seaLevel) {
        this.seaLevel = seaLevel;
        this.strokes = sketch.strokes().size();

        for (int stroke = 0; stroke < this.strokes; stroke++) {
            this.add(sketch.strokes().get(stroke), stroke);
        }

        // Strict points go first, because one that is missing ends the check.
        this.dots.sort(Comparator.comparing((Dot dot) -> !dot.point.strictness().isRequired())
                .thenComparing(dot -> dot.stroke.kind() == StrokeKind.STRUCTURE)
                // Biomes take longer than heights.
                .thenComparing(dot -> dot.stroke.shape().id() != null));
        this.places.sort(Comparator.comparing((Dot place) -> place.stroke.shape().id() != null).thenComparing(place -> place.stroke.shape().line() != LineRule.STRICT)
                .thenComparingInt(place -> place.number * 7 % MOST_LINE_PLACES));
        // Every stroke gets a turn early on, so worlds that are bad at one of them are dropped quickly.
        this.sections.sort(Comparator.comparing((Section section) -> section.stroke.shape().id() != null)
                .thenComparingInt(section -> section.number * 5 % SECTIONS));
    }

    private static double[][] around() {
        List<double[]> places = new ArrayList<>();
        places.add(new double[]{0.0, 0.0});

        for (int i = 0; i < 6; i++) {
            places.add(new double[]{Math.cos(i * Math.TAU / 6.0) * 0.5, Math.sin(i * Math.TAU / 6.0) * 0.5});
        }

        for (int i = 0; i < 8; i++) {
            places.add(new double[]{Math.cos((i + 0.5) * Math.TAU / 8.0), Math.sin((i + 0.5) * Math.TAU / 8.0)});
        }

        return places.toArray(double[][]::new);
    }

    private void add(Stroke stroke, int number) {
        StrokeLine line = new StrokeLine(stroke.points());
        boolean onlyPoints = stroke.kind() == StrokeKind.STRUCTURE;
        double weights = stroke.points().stream().mapToDouble(point -> point.strictness().weight()).sum();
        LineRule rule = stroke.points().size() == 1 ? LineRule.LOOSE : stroke.shape().line();
        double part = (onlyPoints ? 1.0 : rule.pointsPart()) / this.strokes;

        for (int i = 0; i < stroke.points().size(); i++) {
            Stroke.Point point = stroke.points().get(i);
            this.dots.add(new Dot(stroke, point, line.side(i), part * point.strictness().weight() / weights, number, i));
        }

        if (onlyPoints) {
            return;
        }

        if (rule.isWhole()) {
            double[] places = line.everywhere(LINE_SPACING, MOST_LINE_PLACES);

            for (int i = 0; i < places.length; i++) {
                this.places.add(new Dot(stroke, line.at(places[i]), line.side(places[i]), rule.linePart() / this.strokes / places.length, number, i));
            }
        }

        int count = line.end() == 0.0 ? 1 : SECTIONS;

        for (int i = 0; i < count; i++) {
            double place = count == 1 ? 0.0 : line.end() * i / (count - 1);
            Stroke.Point point = line.at(place);
            this.sections.add(new Section(stroke, point, line.side(place), stroke.shape().width() * point.widthFactor() / 2.0,
                    (1.0 - rule.pointsPart() - rule.linePart()) / this.strokes / count, i, number));
        }
    }

    /**
     * @param needed    stops early once this score cannot be reached any more
     * @param confirmed whether to make sure that structures really are there, which takes much longer than all the rest
     * @param lenient   also gives a score to worlds that miss a strict point
     * @return from 0 for nothing alike to 1 for everything as drawn, or {@link #RULED_OUT}
     */
    double score(SeedSearch.World world, int moveX, int moveZ, double needed, boolean confirmed, boolean lenient) {
        double score = 0.0;
        double left = 1.0;
        Ahead ahead = new Ahead(world);

        for (int i = 0; i < this.dots.size(); i++) {
            Dot dot = this.dots.get(i);
            ahead.middles(this.dots, i, moveX, moveZ);
            Found found = this.look(dot, world, ahead, moveX, moveZ, confirmed);

            if (!found.right && dot.point.strictness().isRequired() && !lenient) {
                return RULED_OUT;
            }

            score += found.rating * dot.weight;
            left -= dot.weight;

            if (score + left <= needed) {
                return score;
            }
        }

        int[] missed = new int[this.places.isEmpty() ? 0 : this.strokes];

        for (int i = 0; i < this.places.size(); i++) {
            Dot place = this.places.get(i);
            ahead.middles(this.places, i, moveX, moveZ);
            Found found = this.lookBeside(place, world, ahead, moveX, moveZ);

            if (!found.right && place.stroke.shape().line() == LineRule.STRICT && ++missed[place.strokeNumber] > this.allowedGaps(place.strokeNumber) && !lenient) {
                return RULED_OUT;
            }

            score += found.rating * place.weight;
            left -= place.weight;

            if (score + left <= needed) {
                return score;
            }
        }

        for (Section section : this.sections) {
            score += this.rate(section, world, ahead, moveX, moveZ) * section.weight;
            left -= section.weight;

            if (score + left <= needed) {
                return score;
            }
        }

        return Math.min(1.0, score);
    }

    private int allowedGaps(int stroke) {
        return (int) this.places.stream().filter(place -> place.strokeNumber == stroke).count() / GAPS;
    }

    /** What is really there for every point, in the order of the sketch. */
    List<SeedSearch.StrokeReport> report(Sketch sketch, SeedSearch.World world, int moveX, int moveZ) {
        List<SeedSearch.StrokeReport> reports = new ArrayList<>();
        Ahead ahead = new Ahead(world);

        for (int stroke = 0; stroke < this.strokes; stroke++) {
            int number = stroke;
            double score = 0.0;
            SeedSearch.PointReport[] points = new SeedSearch.PointReport[(int) this.dots.stream().filter(dot -> dot.strokeNumber == number).count()];

            for (Dot dot : this.dots) {
                if (dot.strokeNumber == number) {
                    Found found = this.look(dot, world, ahead, moveX, moveZ, true);
                    score += found.rating * dot.weight;
                    points[dot.number] = new SeedSearch.PointReport(found.height, found.right);
                }
            }

            Boolean[] places = new Boolean[(int) this.places.stream().filter(place -> place.strokeNumber == number).count()];

            for (Dot place : this.places) {
                if (place.strokeNumber == number) {
                    Found found = this.lookBeside(place, world, ahead, moveX, moveZ);
                    score += found.rating * place.weight;
                    places[place.number] = found.right;
                }
            }

            for (Section section : this.sections) {
                if (section.strokeNumber == number) {
                    score += this.rate(section, world, ahead, moveX, moveZ) * section.weight;
                }
            }

            StrokeLine line = new StrokeLine(sketch.strokes().get(stroke).points());
            List<Integer> profile = new ArrayList<>();

            for (double place : line.evenly(PROFILE)) {
                Stroke.Point point = line.at(place);
                profile.add(world.height((int) (point.x() + moveX), (int) (point.z() + moveZ)));
            }

            reports.add(new SeedSearch.StrokeReport(Math.min(1.0, score * this.strokes), Arrays.asList(points), profile, Arrays.asList(places)));
        }

        return reports;
    }

    /** Looks for the best place around a point, and stops at the first one that is right. */
    private Found look(Dot dot, SeedSearch.World world, Ahead ahead, int moveX, int moveZ, boolean confirmed) {
        Stroke.Point point = dot.point;
        double x = point.x() + moveX;
        double z = point.z() + moveZ;

        if (dot.stroke.kind() == StrokeKind.STRUCTURE) {
            double reach = Math.max(16.0, point.placeOff());
            double distance = world.structureDistance(dot.stroke.shape().id(), (int) x, (int) z, reach * 2.0, confirmed);
            return new Found(near(distance, reach), 0, distance <= reach);
        }

        Found best = null;

        for (int i = 0; i < AROUND.length; i++) {
            if (i == 1 || i == 1 + SeedSearch.World.PREPARED) {
                for (int next = i; next < Math.min(AROUND.length, i + SeedSearch.World.PREPARED); next++) {
                    ahead.add((int) (x + AROUND[next][0] * point.placeOff()), (int) (z + AROUND[next][1] * point.placeOff()));
                }

                ahead.prepare(1);
            }

            Found found = this.lookAt(dot, world, (int) (x + AROUND[i][0] * point.placeOff()), (int) (z + AROUND[i][1] * point.placeOff()));

            if (best == null || found.rating > best.rating) {
                best = found;
            }

            if (found.right || point.placeOff() < 4) {
                break;
            }
        }

        return best;
    }

    /** Like for a point, but only across the line. Otherwise a single peak could fill the gaps next to it. */
    private Found lookBeside(Dot place, SeedSearch.World world, Ahead ahead, int moveX, int moveZ) {
        Stroke.Point point = place.point;
        double reach = Math.min(point.placeOff(), Math.max(SMALLEST_REACH, place.stroke.shape().width() * point.widthFactor() / 4.0));
        Found best = null;

        for (int i = 0; i < SIDEWAYS.length; i++) {
            if (i == 1) {
                for (int next = i; next < SIDEWAYS.length; next++) {
                    ahead.add(place.at(0, moveX, SIDEWAYS[next] * reach), place.at(1, moveZ, SIDEWAYS[next] * reach));
                }

                ahead.prepare(1);
            }

            Found found = this.lookAt(place, world, place.at(0, moveX, SIDEWAYS[i] * reach), place.at(1, moveZ, SIDEWAYS[i] * reach));

            if (best == null || found.rating > best.rating) {
                best = found;
            }

            if (found.right) {
                break;
            }
        }

        return best;
    }

    private Found lookAt(Dot dot, SeedSearch.World world, int x, int z) {
        Stroke.Shape shape = dot.stroke.shape();
        StrokeKind kind = dot.stroke.kind();
        int height = world.height(x, z);
        boolean biome = shape.id() == null || shape.id().equals(world.biome(x, height, z));

        if (kind == StrokeKind.BIOME) {
            return new Found(biome ? 1.0 : 0.0, height, biome);
        }

        double off = Math.abs(height - dot.point.height()) - dot.point.heightOff();
        boolean right = off <= 0.0;
        // Just missing it is clearly worse than being right, and closer is always better.
        double rating = right ? 1.0 : 0.8 / (1.0 + off * off / 625.0);

        if (kind.isWater() && height >= this.seaLevel - 1 || (kind == StrokeKind.LAND || kind == StrokeKind.HILLS) && height < this.seaLevel - 1) {
            right = false;
            rating *= 0.3;
        }

        if (kind == StrokeKind.RIVER && right && !this.hasBanks(world, x, z, dot.side, shape.width() * dot.point.widthFactor() / 2.0, shape)) {
            // The sea is not a river.
            right = false;
            rating = 0.4;
        }

        if (kind == StrokeKind.CANYON) {
            double walls = this.walls(world, x, z, height, dot.side, shape.width() * dot.point.widthFactor() / 2.0, shape);
            right &= walls >= 0.75;
            rating *= 0.3 + 0.7 * walls;
        }

        if (!biome) {
            right = false;
            rating *= 0.6;
        }

        return new Found(rating, height, right);
    }

    private double rate(Section section, SeedSearch.World world, Ahead ahead, int moveX, int moveZ) {
        Stroke.Shape shape = section.stroke.shape();
        ahead.across(section, moveX, moveZ);

        return switch (section.stroke.kind()) {
            case BIOME -> this.across(section, moveX, moveZ, (x, z) -> shape.id().equals(world.biome(x, world.height(x, z), z)) ? 1.0 : 0.0);
            case RIVER -> this.river(section, world, moveX, moveZ);
            case CANYON -> {
                int floor = section.height(world, moveX, moveZ, 0.0);
                yield this.walls(world, (int) (section.point.x() + moveX), (int) (section.point.z() + moveZ), floor, section.side, section.radius, shape)
                        * (0.5 + 0.5 * section.alike(floor));
            }
            case MOUNTAINS -> this.mountains(section, world, moveX, moveZ);
            case HILLS, LAND, SEA -> this.across(section, moveX, moveZ, (x, z) -> section.alike(world.height(x, z)));
            case STRUCTURE -> 1.0;
        };
    }

    private double mountains(Section section, SeedSearch.World world, int moveX, int moveZ) {
        double base = this.seaLevel + (section.point.height() - this.seaLevel) * 0.35;
        int top = section.height(world, moveX, moveZ, 0.0);
        double middle = section.alike(top);
        double sides = 0.0;

        for (int side = -1; side <= 1; side += 2) {
            int slope = section.height(world, moveX, moveZ, side * section.radius * 0.5);
            int foot = section.height(world, moveX, moveZ, side * section.radius * 1.2);
            double wide = Math.clamp(1.0 - (base - slope) / 40.0, 0.0, 1.0);
            double ends = Math.clamp((top - foot) / Math.max(20.0, (section.point.height() - this.seaLevel) * 0.4), 0.0, 1.0);
            sides += (wide * 0.5 + ends * 0.5) * this.steepness(section, top, slope, foot) / 2.0;
        }

        return middle * 0.6 + sides * middle * 0.4;
    }

    /** An even slope drops half of its height in each half. The steeper it was drawn, the more has to be in one of them. */
    private double steepness(Section section, int top, int slope, int foot) {
        int wanted = section.stroke.shape().steepness();

        if (wanted == 0 || top <= foot) {
            return 1.0;
        }

        double uneven = Math.clamp(Math.max(top - slope, slope - foot) * 2.0 / (top - foot) - 1.0, 0.0, 1.0);
        return 1.0 - 0.6 * Math.abs(uneven - wanted / 100.0);
    }

    private double river(Section section, SeedSearch.World world, int moveX, int moveZ) {
        double reach = Math.max(section.radius, RIVER_TOLERANCE);
        int lowest = Integer.MAX_VALUE;

        for (int i = 0; i < 5 && lowest >= this.seaLevel - 1; i++) {
            // From the middle to the outside, because the middle is the most likely.
            double offset = (i + 1) / 2 * (i % 2 == 0 ? 0.5 : -0.5) * reach;
            lowest = Math.min(lowest, section.height(world, moveX, moveZ, offset));
        }

        double water = lowest < this.seaLevel - 1 ? 1.0 : 0.5 * Math.clamp(1.0 - (lowest - this.seaLevel) / 30.0, 0.0, 1.0);
        double banks = 0.0;

        for (int side = -1; side <= 1; side += 2) {
            int bank = section.height(world, moveX, moveZ, side * (reach + section.stroke.shape().edge()));
            banks += bank >= this.seaLevel - 1 ? 0.5 : 0.0;
        }

        // Banks alone are worth nothing: that would make every meadow look like a river.
        return water * (0.65 + 0.35 * banks);
    }

    private boolean hasBanks(SeedSearch.World world, int x, int z, double[] side, double radius, Stroke.Shape shape) {
        double reach = Math.max(radius, RIVER_TOLERANCE) * 2.0 + shape.edge();

        for (int direction = -1; direction <= 1; direction += 2) {
            if (world.height((int) (x + side[0] * reach * direction), (int) (z + side[1] * reach * direction)) < this.seaLevel - 1) {
                return false;
            }
        }

        return true;
    }

    /** Whether the ground rises enough on both sides of a canyon. */
    private double walls(SeedSearch.World world, int x, int z, int floor, double[] side, double radius, Stroke.Shape shape) {
        double walls = 0.0;

        for (int direction = -1; direction <= 1; direction += 2) {
            double offset = direction * (radius + shape.edge());
            int rim = world.height((int) (x + side[0] * offset), (int) (z + side[1] * offset));
            walls += Math.clamp((rim - floor) / Math.max(1.0, shape.depth() * 0.8), 0.0, 1.0) / 2.0;
        }

        return walls;
    }

    /** The middle and two places near the edge, which only match when the whole width is right. */
    private double across(Section section, int moveX, int moveZ, Check check) {
        double sum = 0.0;
        // A single round spot has no direction, so it is checked in four.
        int checks = section.stroke.points().size() == 1 ? 5 : 3;

        for (int i = 0; i < checks; i++) {
            double offset = i == 0 ? 0.0 : (i % 2 == 0 ? 0.7 : -0.7) * section.radius;
            double along = i > 2 ? offset : 0.0;
            double sideways = i > 2 ? 0.0 : offset;
            sum += check.at((int) (section.point.x() + moveX + section.side[0] * sideways - section.side[1] * along),
                    (int) (section.point.z() + moveZ + section.side[1] * sideways + section.side[0] * along));
        }

        return sum / checks;
    }

    static double near(double distance, double radius) {
        return Math.clamp(2.0 - distance / Math.max(1.0, radius), 0.0, 1.0);
    }

    @FunctionalInterface
    private interface Check {
        double at(int x, int z);
    }

    private record Dot(Stroke stroke, Stroke.Point point, double[] side, double weight, int strokeNumber, int number) {
        /** Where it is after moving it, across the line, too. The axis is 0 from west to east and 1 from north to south. */
        private int at(int axis, int move, double sideways) {
            return (int) ((axis == 0 ? this.point.x() : this.point.z()) + move + this.side[axis] * sideways);
        }
    }

    /** Tells the world which places are probably needed next. The results are the same without it. */
    private static final class Ahead {
        private final SeedSearch.World world;
        private final int[] places = new int[SeedSearch.World.PREPARED * 2];
        private int count;

        private Ahead(SeedSearch.World world) {
            this.world = world;
        }

        private void add(int x, int z) {
            if (this.count < SeedSearch.World.PREPARED) {
                this.places[this.count] = x;
                this.places[SeedSearch.World.PREPARED + this.count++] = z;
            }
        }

        private void prepare(int group) {
            if (this.count > 1) {
                for (int i = this.count; i < SeedSearch.World.PREPARED; i++) {
                    this.places[i] = this.places[0];
                    this.places[SeedSearch.World.PREPARED + i] = this.places[SeedSearch.World.PREPARED];
                }

                this.world.prepare(group, this.places);
            }

            this.count = 0;
        }

        private void middles(List<Dot> dots, int from, int moveX, int moveZ) {
            if (from % SeedSearch.World.PREPARED == 0) {
                for (Dot dot : dots.subList(from, Math.min(dots.size(), from + SeedSearch.World.PREPARED))) {
                    this.add((int) (dot.point.x() + moveX), (int) (dot.point.z() + moveZ));
                }

                this.prepare(0);
            }
        }

        /** Every kind looks at other places. */
        private void across(Section section, int moveX, int moveZ) {
            double radius = section.radius;
            double reach = Math.max(radius, RIVER_TOLERANCE);
            double edge = section.stroke.shape().edge();
            double[] offsets = switch (section.stroke.kind()) {
                case MOUNTAINS -> new double[]{0.0, -radius * 0.5, -radius * 1.2, radius * 0.5, radius * 1.2};
                case RIVER -> new double[]{0.0, -0.5 * reach, 0.5 * reach, -reach, reach, -(reach + edge), reach + edge};
                case CANYON -> new double[]{0.0, -(radius + edge), radius + edge};
                case HILLS, LAND, SEA, BIOME -> new double[]{0.0, -0.7 * radius, 0.7 * radius};
                case STRUCTURE -> new double[0];
            };

            double x = section.point.x() + moveX;
            double z = section.point.z() + moveZ;

            if (section.stroke.kind() == StrokeKind.CANYON) {
                x = (int) x;
                z = (int) z;
            }

            for (double offset : offsets) {
                this.add((int) (x + section.side[0] * offset), (int) (z + section.side[1] * offset));
            }

            this.prepare(2);
        }
    }

    /** @param right whether it is within everything that the point allows */
    private record Found(double rating, int height, boolean right) {
    }

    /** A cut straight across a stroke. The side is the direction of the cut. */
    private record Section(Stroke stroke, Stroke.Point point, double[] side, double radius, double weight, int number, int strokeNumber) {
        private int height(SeedSearch.World world, int moveX, int moveZ, double offset) {
            return world.height((int) (this.point.x() + moveX + this.side[0] * offset), (int) (this.point.z() + moveZ + this.side[1] * offset));
        }

        private double alike(int height) {
            return Math.clamp(1.0 - (Math.abs(height - this.point.height()) - this.point.heightOff() - 10.0) / FADE, 0.0, 1.0);
        }
    }
}
