package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Tries random seeds until one looks enough like a sketch. It only reads worlds and never changes them.
 *
 * <p>Most seeds are dropped after a rough look: their ground is estimated on a coarse grid once, and the sketch slides
 * over that grid, which tries hundreds of places for the price of one. Only the most promising seeds are compared
 * precisely.
 */
public final class SeedSearch implements AutoCloseable {
    /** How many grid cells the sketch can move to each side. */
    private static final int RANGE = 14;
    private static final int PROBES_PER_STROKE = 10;
    /** One in this many seeds gets a precise look. */
    private static final int SELECTION = 20;
    private static final int SMALLEST_MOVE = 8;

    private final Worlds worlds;
    private final Wishes wishes;
    private final double cutoff;
    private final int seaLevel;
    private final int step;
    private final int originX;
    private final int originZ;
    private final int columns;
    private final int rows;
    private final boolean needsBiomes;
    private final boolean needsStructures;
    private final List<Probe> probes = new ArrayList<>();
    private final Consumer<Throwable> onError;

    private final AtomicReference<Match> best = new AtomicReference<>();
    private final AtomicInteger tried = new AtomicInteger();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final RoughScores roughScores = new RoughScores();

    /** @param cutoff the search ends by itself as soon as a world is at least this much alike, from 0 to 1 */
    public SeedSearch(Sketch sketch, int seaLevel, double cutoff, Worlds worlds, int threads, Consumer<Throwable> onError) {
        this.worlds = worlds;
        this.wishes = new Wishes(sketch, seaLevel);
        this.cutoff = cutoff;
        this.seaLevel = seaLevel;
        this.onError = onError;
        this.needsBiomes = sketch.strokes().stream()
                .anyMatch(stroke -> stroke.kind() != StrokeKind.STRUCTURE && stroke.shape().id() != null);

        this.needsStructures = sketch.strokes().stream().anyMatch(stroke -> stroke.kind() == StrokeKind.STRUCTURE);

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

        double size = Math.max(maxX - minX, maxZ - minZ);
        this.step = Math.clamp((int) (size / 14.0) / 16 * 16, 32, 512);
        this.originX = Math.floorDiv((int) minX, this.step) * this.step - RANGE * this.step;
        this.originZ = Math.floorDiv((int) minZ, this.step) * this.step - RANGE * this.step;
        this.columns = (int) ((maxX - this.originX) / this.step) + RANGE + 2;
        this.rows = (int) ((maxZ - this.originZ) / this.step) + RANGE + 2;

        for (Stroke stroke : sketch.strokes()) {
            this.addProbes(stroke, sketch.strokes().size());
        }

        for (int i = 0; i < threads; i++) {
            Thread thread = new Thread(this::run, "TerraSketch Seed Search " + (i + 1));
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.start();
        }
    }

    private void addProbes(Stroke stroke, int strokes) {
        StrokeLine line = new StrokeLine(stroke.points());
        int count = line.size() == 1 ? 1 : PROBES_PER_STROKE;

        for (int i = 0; i < count; i++) {
            int index = (int) ((i + 0.5) / count * line.size());
            int before = Math.max(0, index - 1);
            int after = Math.min(line.size() - 1, index + 1);
            double dx = line.x(after) - line.x(before);
            double dz = line.z(after) - line.z(before);
            double length = Math.max(1.0, Math.hypot(dx, dz));
            double side = stroke.shape().width() * line.factor(index) / 2.0 + stroke.shape().edge() + this.step * 0.5;
            this.probes.add(new Probe(stroke, line.x(index), line.z(index), this.cell(line.x(index), line.z(index)),
                    this.cell(line.x(index) - dz / length * side, line.z(index) + dx / length * side),
                    this.cell(line.x(index) + dz / length * side, line.z(index) - dx / length * side),
                    1.0 / count / strokes));
        }
    }

    private int cell(double x, double z) {
        int column = Math.clamp((int) Math.round((x - this.originX) / this.step), RANGE, this.columns - RANGE - 1);
        int row = Math.clamp((int) Math.round((z - this.originZ) / this.step), RANGE, this.rows - RANGE - 1);
        return row * this.columns + column;
    }

    private void run() {
        SplittableRandom random = new SplittableRandom(System.nanoTime() ^ Thread.currentThread().threadId() * 0x9E3779B97F4A7C15L);

        try {
            while (!this.stopped.get()) {
                this.trySeed(random.nextLong());
            }
        } catch (Throwable error) {
            if (!this.stopped.getAndSet(true)) {
                this.onError.accept(error);
            }
        }
    }

    private void trySeed(long seed) {
        World world = this.worlds.open(seed);
        Match rough = this.lookRoughly(seed, world);

        if (rough != null && this.roughScores.isPromising(rough.score)) {
            this.lookPrecisely(world, rough);
        }

        this.tried.incrementAndGet();
    }

    private Match lookRoughly(long seed, World world) {
        int[] heights = new int[this.columns * this.rows];
        String[] biomes = new String[this.needsBiomes ? heights.length : 0];

        for (int i = 0; i < heights.length; i++) {
            if (this.stopped.get()) {
                return null;
            }

            int x = this.originX + i % this.columns * this.step;
            int z = this.originZ + i / this.columns * this.step;
            heights[i] = world.roughHeight(x, z);

            if (this.needsBiomes) {
                biomes[i] = world.biome(x, heights[i], z);
            }
        }

        Match found = null;

        for (int moveZ = -RANGE; moveZ <= RANGE; moveZ++) {
            for (int moveX = -RANGE; moveX <= RANGE; moveX++) {
                double needed = found == null ? -1.0 : found.score;
                double score = this.roughScore(world, heights, biomes, moveX, moveZ, needed);

                if (score > needed) {
                    found = new Match(seed, moveX * this.step, moveZ * this.step, score);
                }
            }
        }

        return found;
    }

    private double roughScore(World world, int[] heights, String[] biomes, int moveX, int moveZ, double needed) {
        int move = moveZ * this.columns + moveX;
        double score = 0.0;
        double left = 1.0;

        for (Probe probe : this.probes) {
            Stroke.Shape shape = probe.stroke.shape();
            double rating;

            if (probe.stroke.kind() == StrokeKind.STRUCTURE) {
                double radius = shape.width() / 2.0;
                rating = shape.id() == null ? 0.0 : Wishes.near(world.structureDistance(shape.id(),
                        (int) probe.x + moveX * this.step, (int) probe.z + moveZ * this.step, radius * 2.0, false), radius);
            } else {
                rating = this.rateGround(probe, heights, move);

                if (shape.id() != null) {
                    double biome = shape.id().equals(biomes[probe.middle + move]) ? 1.0 : 0.0;
                    rating = probe.stroke.kind() == StrokeKind.BIOME ? biome : rating * 0.7 + biome * 0.3;
                }
            }

            score += rating * probe.weight;
            left -= probe.weight;

            if (score + left <= needed) {
                return score;
            }
        }

        return score;
    }

    private double rateGround(Probe probe, int[] heights, int move) {
        Stroke.Shape shape = probe.stroke.shape();
        int middle = heights[probe.middle + move];
        int sides = Math.max(heights[probe.left + move], heights[probe.right + move]);

        return switch (probe.stroke.kind()) {
            case MOUNTAINS -> Wishes.between(middle, shape.low(), shape.high(), Math.max(20.0, shape.low() - this.seaLevel));
            case HILLS, LAND, SEA -> Wishes.between(middle, shape.low(), shape.high(), 40.0);
            case RIVER -> middle < this.seaLevel - 1 ? sides >= this.seaLevel ? 1.0 : 0.4
                    : Math.clamp(1.0 - (middle - this.seaLevel) / 40.0, 0.0, 0.7);
            case CANYON -> Math.clamp((sides - middle) / Math.max(1.0, (shape.high() - shape.low()) * 0.7), 0.0, 1.0)
                    * Wishes.between(middle, shape.low() - 10.0, shape.high(), 40.0);
            case BIOME, STRUCTURE -> 1.0;
        };
    }

    /** Compares exactly, and moves the sketch around in ever smaller steps to where it fits best. */
    private void lookPrecisely(World world, Match rough) {
        Match known = this.best.get();
        double record = known == null ? 0.0 : known.score;
        int moveX = rough.moveX;
        int moveZ = rough.moveZ;
        // Moving it a little usually helps, so places that are nearly as good as the record get a chance.
        double score = this.wishes.score(world, moveX, moveZ, record * 0.75, false);

        if (score < record * 0.75) {
            return;
        }

        for (int distance = this.step / 2; distance >= SMALLEST_MOVE && !this.stopped.get(); distance /= 2) {
            for (int direction = 0; direction < 4; direction++) {
                int nextX = moveX + (direction == 0 ? distance : direction == 1 ? -distance : 0);
                int nextZ = moveZ + (direction == 2 ? distance : direction == 3 ? -distance : 0);
                double next = this.wishes.score(world, nextX, nextZ, score, false);

                if (next > score) {
                    score = next;
                    moveX = nextX;
                    moveZ = nextZ;
                }
            }
        }

        if (score > record && this.needsStructures) {
            score = this.wishes.score(world, moveX, moveZ, record, true);
        }

        if (!this.stopped.get() && score > record) {
            Match match = new Match(rough.seed, moveX, moveZ, score);
            Match winner = this.best.accumulateAndGet(match, (a, b) -> a == null || b.score > a.score ? b : a);

            if (winner.score >= this.cutoff) {
                this.stopped.set(true);
            }
        }
    }

    /** The best world so far, or null before the first one is done. */
    public Match best() {
        return this.best.get();
    }

    public int triedSeeds() {
        return this.tried.get();
    }

    /** Whether a world that is good enough was found, or something went wrong. */
    public boolean isDone() {
        return this.stopped.get();
    }

    @Override
    public void close() {
        this.stopped.set(true);
    }

    /** Opens the terrain of a seed. Called from many threads at once. */
    @FunctionalInterface
    public interface Worlds {
        World open(long seed);
    }

    /** The terrain of one seed, used by one thread. */
    public interface World {
        /** The highest solid block. */
        int height(int blockX, int blockZ);

        /** An estimate of {@link #height} that is much faster. */
        int roughHeight(int blockX, int blockZ);

        String biome(int blockX, int blockY, int blockZ);

        /**
         * How far away the closest structure of a kind is, or the largest distance if there is none within it.
         *
         * @param confirmed whether to make sure that it really can be there, which takes longer
         */
        double structureDistance(String id, int blockX, int blockZ, double largest, boolean confirmed);
    }

    /**
     * @param moveX how far the sketch has to move to be at the matching place
     * @param score from 0 for nothing alike to 1 for everything
     */
    public record Match(long seed, int moveX, int moveZ, double score) {
    }

    private record Probe(Stroke stroke, double x, double z, int middle, int left, int right, double weight) {
    }

    /** Remembers recent rough scores, to know which ones are among the best. */
    private static final class RoughScores {
        private final double[] recent = new double[SELECTION * 10];
        private int count;

        private synchronized boolean isPromising(double score) {
            int known = Math.min(this.count, this.recent.length);
            long better = Arrays.stream(this.recent, 0, known).filter(other -> other > score).count();
            this.recent[this.count % this.recent.length] = score;
            this.count++;
            return better <= known / SELECTION;
        }
    }
}
