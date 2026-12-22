package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Drops most seeds quickly. The sketch slides over a coarse grid of estimated heights, which tries hundreds of places in
 * one world. A height is only calculated once something asks for it, and strict points are asked for first, so a world
 * without anything like them costs very little.
 */
final class RoughLook {
    /** How many grid cells the sketch can move to each side. An even number, because every second place is tried first. */
    static final int RANGE = 14;
    private static final int SECTIONS = 6;
    private static final int WHOLE_SECTIONS = 12;
    /** Estimated heights are about this far off, and the grid can just miss a peak. */
    private static final int SLACK = 25;
    private static final double FADE = 50.0;
    private static final int UNKNOWN = Integer.MIN_VALUE;

    private final int seaLevel;
    private final int originX;
    private final int originZ;
    private final int columns;
    private final int rows;
    private final int step;
    private final int required;
    private final Probe[] probes;

    RoughLook(Sketch sketch, int seaLevel) {
        this.seaLevel = seaLevel;
        double minX = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;

        for (Stroke stroke : sketch.strokes()) {
            for (Stroke.Point point : stroke.points()) {
                double reach = stroke.shape().width() * point.widthFactor() / 2.0 + stroke.shape().edge();
                minX = Math.min(minX, point.x() - reach);
                minZ = Math.min(minZ, point.z() - reach);
                maxX = Math.max(maxX, point.x() + reach);
                maxZ = Math.max(maxZ, point.z() + reach);
            }
        }

        this.step = Math.clamp((int) (Math.max(maxX - minX, maxZ - minZ) / 14.0) / 16 * 16, 32, 512);
        this.originX = Math.floorDiv((int) minX, this.step) * this.step - RANGE * this.step;
        this.originZ = Math.floorDiv((int) minZ, this.step) * this.step - RANGE * this.step;
        this.columns = (int) ((maxX - this.originX) / this.step) + RANGE + 2;
        this.rows = (int) ((maxZ - this.originZ) / this.step) + RANGE + 2;

        List<Probe> all = new ArrayList<>();

        for (Stroke stroke : sketch.strokes()) {
            this.addProbes(stroke, sketch.strokes().size(), all);
        }

        // Extreme heights are the rarest, so those rule out the most.
        all.sort(Comparator.comparing((Probe probe) -> !probe.required).thenComparing(probe -> probe.kind == StrokeKind.STRUCTURE)
                .thenComparingInt(probe -> -Math.abs(probe.height - seaLevel - 15)));
        this.probes = all.toArray(Probe[]::new);
        this.required = (int) all.stream().filter(probe -> probe.required).count();
    }

    private void addProbes(Stroke stroke, int strokes, List<Probe> all) {
        StrokeLine line = new StrokeLine(stroke.points());
        double weights = stroke.points().stream().mapToDouble(point -> point.strictness().weight()).sum();
        LineRule rule = stroke.shape().line();
        boolean onlyPoints = stroke.kind() == StrokeKind.STRUCTURE || line.end() == 0.0;

        for (int i = 0; i < stroke.points().size(); i++) {
            Stroke.Point point = stroke.points().get(i);
            all.add(this.probe(stroke, line, i, point.strictness().weight() / weights * (onlyPoints ? 1.0 : rule.pointsPart()) / strokes, point.strictness().isRequired()));
        }

        if (onlyPoints) {
            return;
        }

        int count = rule.isWhole() ? WHOLE_SECTIONS : SECTIONS;

        for (double place : line.everywhere(1.0, count)) {
            all.add(this.probe(stroke, line, place, (1.0 - rule.pointsPart()) / count / strokes, false));
        }
    }

    private Probe probe(Stroke stroke, StrokeLine line, double place, double weight, boolean required) {
        Stroke.Point point = line.at(place);
        double[] side = line.side(place);
        double offset = stroke.shape().width() * point.widthFactor() / 2.0 + stroke.shape().edge() + this.step * 0.5;
        return new Probe(stroke.kind(), stroke.shape().id(), point.x(), point.z(), side[0] * offset, side[1] * offset, this.cell(point.x(), point.z()),
                this.cell(point.x() - side[0] * offset, point.z() - side[1] * offset),
                this.cell(point.x() + side[0] * offset, point.z() + side[1] * offset),
                point.height(), point.heightOff() + SLACK, stroke.shape().depth(), Math.max(16, point.placeOff()), required, weight);
    }

    private int cell(double x, double z) {
        int column = Math.clamp((int) Math.round((x - this.originX) / this.step), RANGE, this.columns - RANGE - 1);
        int row = Math.clamp((int) Math.round((z - this.originZ) / this.step), RANGE, this.rows - RANGE - 1);
        return row * this.columns + column;
    }

    /** The same look for the native search. Biomes and structures have to be looked at afterwards. */
    RoughLayout layout() {
        int[] wholes = new int[this.probes.length * 13];
        float[] parts = new float[this.probes.length * 2];

        for (int i = 0; i < this.probes.length; i++) {
            Probe probe = this.probes[i];
            int kind = switch (probe.kind) {
                case LAND, HILLS -> 0;
                case SEA -> 1;
                case MOUNTAINS -> 2;
                case CANYON -> 3;
                case RIVER -> 4;
                case BIOME, STRUCTURE -> 5;
            };
            int[] values = {kind, probe.middle, probe.left, probe.right, probe.height, probe.heightOff, probe.required ? 1 : 0,
                    (int) probe.x, (int) probe.z, (int) (probe.x - probe.sideX), (int) (probe.z - probe.sideZ), (int) (probe.x + probe.sideX), (int) (probe.z + probe.sideZ)};
            System.arraycopy(values, 0, wholes, i * 13, 13);
            parts[i * 2] = probe.depth;
            parts[i * 2 + 1] = (float) probe.weight;
        }

        return new RoughLayout(new int[]{this.originX, this.originZ, this.columns, this.rows, this.step}, wholes, parts);
    }

    /**
     * Whether heights alone say so little about this drawing that biomes and structures have to choose the place as well.
     * Otherwise it is faster to look for the right ones at the places that have the right heights.
     */
    boolean needsMoreThanHeights() {
        double heights = Arrays.stream(this.probes).filter(probe -> probe.kind != StrokeKind.BIOME && probe.kind != StrokeKind.STRUCTURE)
                .mapToDouble(probe -> probe.weight).sum();
        return heights < 0.25;
    }

    boolean hasMoreThanHeights() {
        return Arrays.stream(this.probes).anyMatch(probe -> probe.id != null);
    }

    /**
     * Looks at everything that was drawn, but only close to a place where the heights are already right.
     *
     * @return the best place, or null if none is better than needed
     */
    SeedSearch.Match lookAround(SeedSearch.Match found, SeedSearch.World world, double needed) {
        int bestX = 0;
        int bestZ = 0;
        double best = -1.0;

        // The place itself first, because the others are hardly ever better.
        for (int i = 0; i < 9; i++) {
            int place = (i + 4) % 9;
            int x = found.moveX() + (place % 3 - 1) * this.step;
            int z = found.moveZ() + (place / 3 - 1) * this.step;
            double score = this.scoreAt(world, x, z, Math.max(best, needed));

            if (score > best) {
                best = score;
                bestX = x;
                bestZ = z;
            }
        }

        return best > needed ? new SeedSearch.Match(found.seed(), bestX, bestZ, best, found.complete()) : null;
    }

    private double scoreAt(SeedSearch.World world, int moveX, int moveZ, double needed) {
        double score = 0.0;
        double left = 1.0;

        for (Probe probe : this.probes) {
            int x = (int) probe.x + moveX;
            int z = (int) probe.z + moveZ;
            double rating;

            if (probe.kind == StrokeKind.STRUCTURE) {
                rating = Wishes.near(world.structureDistance(probe.id, x, z, probe.placeOff * 2.0, false), probe.placeOff);
            } else {
                int middle = world.roughHeight(x, z);
                double biome = probe.id == null || probe.id.equals(world.biome(x, middle, z)) ? 1.0 : 0.0;
                int sides = probe.kind == StrokeKind.RIVER || probe.kind == StrokeKind.CANYON
                        ? Math.max(world.roughHeight((int) (x - probe.sideX), (int) (z - probe.sideZ)), world.roughHeight((int) (x + probe.sideX), (int) (z + probe.sideZ))) : 0;
                rating = probe.kind == StrokeKind.BIOME ? biome : this.rateHeight(probe, middle, sides) * (0.7 + 0.3 * biome);
            }

            score += rating * probe.weight;
            left -= probe.weight;

            if (score + left <= needed) {
                return score;
            }
        }

        return score;
    }

    int step() {
        return this.step;
    }

    boolean hasRequired() {
        return this.required > 0;
    }

    /**
     * @param needed  places that cannot be better than this are not interesting
     * @param lenient also looks at places that miss a strict point
     * @return the most promising place, or null if there is none
     */
    SeedSearch.Match look(long seed, SeedSearch.World world, double needed, boolean lenient) {
        Grid grid = new Grid(world);
        int[] moves = new int[(RANGE + 1) * (RANGE + 1)];
        int count = 0;

        for (int z = -RANGE; z <= RANGE; z += 2) {
            for (int x = -RANGE; x <= RANGE; x += 2) {
                moves[count++] = z * this.columns + x;
            }
        }

        if (!lenient) {
            // One strict point at a time for all places, so the second one is only read where the first one fits.
            for (int i = 0; i < this.required && count > 0; i++) {
                int kept = 0;

                for (int j = 0; j < count; j++) {
                    if (this.fits(this.probes[i], grid, moves[j])) {
                        moves[kept++] = moves[j];
                    }
                }

                count = kept;
            }
        }

        int best = UNKNOWN;
        double bestScore = needed;

        for (int i = 0; i < count; i++) {
            double score = this.score(grid, moves[i], bestScore);

            if (score > bestScore) {
                bestScore = score;
                best = moves[i];
            }
        }

        if (best == UNKNOWN) {
            return null;
        }

        int middle = best;

        for (int z = -1; z <= 1; z++) {
            for (int x = -1; x <= 1; x++) {
                int move = middle + z * this.columns + x;

                if (move != middle && this.isInside(move) && (lenient || this.fitsAll(grid, move))) {
                    double score = this.score(grid, move, bestScore);

                    if (score > bestScore) {
                        bestScore = score;
                        best = move;
                    }
                }
            }
        }

        return new SeedSearch.Match(seed, this.moveX(best) * this.step, this.moveZ(best) * this.step, bestScore, !lenient);
    }

    private int moveZ(int move) {
        return Math.floorDiv(move + RANGE, this.columns);
    }

    private int moveX(int move) {
        return move - this.moveZ(move) * this.columns;
    }

    private boolean isInside(int move) {
        return Math.abs(this.moveZ(move)) <= RANGE && Math.abs(this.moveX(move)) <= RANGE;
    }

    private boolean fitsAll(Grid grid, int move) {
        for (int i = 0; i < this.required; i++) {
            if (!this.fits(this.probes[i], grid, move)) {
                return false;
            }
        }

        return true;
    }

    private boolean fits(Probe probe, Grid grid, int move) {
        return switch (probe.kind) {
            case STRUCTURE -> grid.structure(probe, move) <= probe.placeOff * 1.5 + this.step;
            // Biomes on a coarse grid say too little about whether one is close by.
            case BIOME -> true;
            // A peak is easily missed by the grid, but the ground cannot be higher than the peak.
            case MOUNTAINS -> grid.height(probe.middle + move) >= probe.height - probe.heightOff - SLACK
                    && grid.height(probe.middle + move) <= probe.height + probe.heightOff;
            case RIVER -> grid.height(probe.middle + move) <= this.seaLevel + SLACK;
            case SEA -> grid.height(probe.middle + move) <= this.seaLevel + 5 && Math.abs(grid.height(probe.middle + move) - probe.height) <= probe.heightOff;
            case LAND, HILLS, CANYON -> Math.abs(grid.height(probe.middle + move) - probe.height) <= probe.heightOff;
        };
    }

    private double score(Grid grid, int move, double needed) {
        double score = 0.0;
        double left = 1.0;

        for (Probe probe : this.probes) {
            score += this.rate(probe, grid, move) * probe.weight;
            left -= probe.weight;

            if (score + left <= needed) {
                return score;
            }
        }

        return score;
    }

    private double rate(Probe probe, Grid grid, int move) {
        if (probe.kind == StrokeKind.STRUCTURE) {
            return Wishes.near(grid.structure(probe, move), probe.placeOff);
        }

        double biome = probe.id == null ? 1.0 : probe.id.equals(grid.biome(probe.middle + move)) ? 1.0 : 0.0;

        if (probe.kind == StrokeKind.BIOME) {
            return biome;
        }

        int sides = probe.kind == StrokeKind.RIVER || probe.kind == StrokeKind.CANYON
                ? Math.max(grid.height(probe.left + move), grid.height(probe.right + move)) : 0;
        return this.rateHeight(probe, grid.height(probe.middle + move), sides) * (0.7 + 0.3 * biome);
    }

    /** @param sides the highest ground next to it, which only rivers and canyons need */
    private double rateHeight(Probe probe, int middle, int sides) {
        double rating = Math.clamp(1.0 - (Math.abs(middle - probe.height) - probe.heightOff) / FADE, 0.0, 1.0);

        return switch (probe.kind) {
            case RIVER -> middle < this.seaLevel - 1 ? sides >= this.seaLevel ? 1.0 : 0.4 : Math.clamp(1.0 - (middle - this.seaLevel) / 40.0, 0.0, 0.7);
            case CANYON -> rating * Math.clamp((sides - middle) / Math.max(1.0, probe.depth * 0.7), 0.0, 1.0);
            default -> rating;
        };
    }

    private record Probe(StrokeKind kind, String id, double x, double z, double sideX, double sideZ, int middle, int left, int right, int height, int heightOff,
                         int depth, int placeOff, boolean required, double weight) {
    }

    /** The heights of one world, as far as anything asked for them. */
    private final class Grid {
        private final SeedSearch.World world;
        private final int[] heights = new int[RoughLook.this.columns * RoughLook.this.rows];
        private String[] biomes;

        private Grid(SeedSearch.World world) {
            this.world = world;
            Arrays.fill(this.heights, UNKNOWN);
        }

        private int height(int cell) {
            int height = this.heights[cell];

            if (height == UNKNOWN) {
                height = this.world.roughHeight(this.x(cell), this.z(cell));
                this.heights[cell] = height;
            }

            return height;
        }

        private String biome(int cell) {
            if (this.biomes == null) {
                this.biomes = new String[this.heights.length];
            }

            if (this.biomes[cell] == null) {
                this.biomes[cell] = this.world.biome(this.x(cell), this.height(cell), this.z(cell));
            }

            return this.biomes[cell];
        }

        private double structure(Probe probe, int move) {
            return this.world.structureDistance(probe.id, (int) probe.x + RoughLook.this.moveX(move) * RoughLook.this.step,
                    (int) probe.z + RoughLook.this.moveZ(move) * RoughLook.this.step, probe.placeOff * 2.0 + RoughLook.this.step, false);
        }

        private int x(int cell) {
            return RoughLook.this.originX + cell % RoughLook.this.columns * RoughLook.this.step;
        }

        private int z(int cell) {
            return RoughLook.this.originZ + cell / RoughLook.this.columns * RoughLook.this.step;
        }
    }
}
