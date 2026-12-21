package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Looks for a world that already looks like a sketch. For each seed it reads the ground on a coarse grid once, and then
 * slides the sketch over that grid, which tries many hundreds of places for the price of one.
 */
public final class SeedSearch implements AutoCloseable {
    /** How many grid cells the sketch can move to each side. */
    private static final int RANGE = 14;
    private static final int PROBES_PER_STROKE = 10;

    private final Worlds worlds;
    private final int seaLevel;
    private final int step;
    private final int originX;
    private final int originZ;
    private final int columns;
    private final int rows;
    private final List<Probe> probes = new ArrayList<>();
    private final Consumer<Throwable> onError;

    private final AtomicReference<Match> best = new AtomicReference<>();
    private final AtomicInteger tried = new AtomicInteger();
    private final AtomicBoolean stopped = new AtomicBoolean();

    public SeedSearch(Sketch sketch, int seaLevel, Worlds worlds, int threads, Consumer<Throwable> onError) {
        this.worlds = worlds;
        this.seaLevel = seaLevel;
        this.onError = onError;

        double minX = Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxZ = -Double.MAX_VALUE;

        for (Stroke stroke : sketch.strokes()) {
            for (Stroke.Point point : stroke.points()) {
                double reach = stroke.shape().width() / 2.0 + stroke.shape().edge();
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
            this.probes.add(new Probe(stroke, this.cell(line.x(index), line.z(index)),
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
        int[] heights = new int[this.columns * this.rows];
        String[] biomes = new String[heights.length];

        for (int i = 0; i < heights.length; i++) {
            if (this.stopped.get()) {
                return;
            }

            int x = this.originX + i % this.columns * this.step;
            int z = this.originZ + i / this.columns * this.step;
            heights[i] = world.height(x, z);
            biomes[i] = world.biome(x, heights[i], z);
        }

        for (int moveZ = -RANGE; moveZ <= RANGE; moveZ++) {
            for (int moveX = -RANGE; moveX <= RANGE; moveX++) {
                Match known = this.best.get();
                double score = this.score(heights, biomes, moveZ * this.columns + moveX, known == null ? -1.0 : known.score);

                if (known == null || score > known.score) {
                    Match match = new Match(seed, moveX * this.step, moveZ * this.step, score);
                    this.best.accumulateAndGet(match, (a, b) -> a == null || b.score > a.score ? b : a);
                }
            }
        }

        this.tried.incrementAndGet();
    }

    private double score(int[] heights, String[] biomes, int move, double needed) {
        double score = 0.0;
        double left = 1.0;

        for (Probe probe : this.probes) {
            score += this.rate(probe, heights, biomes, move) * probe.weight;
            left -= probe.weight;

            if (score + left <= needed) {
                return score;
            }
        }

        return score;
    }

    private double rate(Probe probe, int[] heights, String[] biomes, int move) {
        Stroke.Shape shape = probe.stroke.shape();
        int middle = heights[probe.middle + move];
        int sides = Math.max(heights[probe.left + move], heights[probe.right + move]);

        double ground = switch (probe.stroke.kind()) {
            case MOUNTAINS -> middle < shape.low()
                    ? Math.clamp((double) (middle - this.seaLevel) / Math.max(1, shape.low() - this.seaLevel), 0.0, 1.0)
                    : Math.clamp(1.0 - (double) (middle - shape.high()) / Math.max(40, shape.high()), 0.0, 1.0);
            case HILLS -> inside(middle, shape.low(), shape.high(), 60.0);
            case LAND -> inside(middle, this.seaLevel, Math.max(this.seaLevel, shape.high()), 60.0);
            case SEA -> middle < this.seaLevel - 1 ? 1.0 : Math.clamp(1.0 - (middle - this.seaLevel) / 80.0, 0.0, 0.5);
            case RIVER -> middle < this.seaLevel - 1 ? sides >= this.seaLevel ? 1.0 : 0.6
                    : Math.clamp(1.0 - (middle - this.seaLevel) / 60.0, 0.0, 0.6);
            case CANYON -> middle < this.seaLevel - 1 ? 0.0
                    : Math.clamp((sides - middle) / Math.max(1.0, (shape.high() - shape.low()) * 0.7), 0.0, 1.0);
            case BIOME -> 0.0;
        };

        if (shape.biome() == null) {
            return probe.stroke.kind() == StrokeKind.BIOME ? 1.0 : ground;
        }

        double biome = shape.biome().equals(biomes[probe.middle + move]) ? 1.0 : 0.0;
        return probe.stroke.kind() == StrokeKind.BIOME ? biome : ground * 0.7 + biome * 0.3;
    }

    private static double inside(int height, int low, int high, double tolerance) {
        int distance = Math.max(0, Math.max(low - height, height - high));
        return Math.clamp(1.0 - distance / tolerance, 0.0, 1.0);
    }

    /** The best world so far, or null before the first one is done. */
    public Match best() {
        return this.best.get();
    }

    public int triedSeeds() {
        return this.tried.get();
    }

    /** How many places were compared, over all seeds. */
    public long triedPlaces() {
        return (long) this.tried.get() * (RANGE * 2 + 1) * (RANGE * 2 + 1);
    }

    @Override
    public void close() {
        this.stopped.set(true);
    }

    /** Opens the natural terrain of a seed. Called from many threads at once. */
    @FunctionalInterface
    public interface Worlds {
        World open(long seed);
    }

    /** The natural terrain of one seed, used by one thread. */
    public interface World {
        int height(int blockX, int blockZ);

        String biome(int blockX, int blockY, int blockZ);
    }

    /**
     * @param moveX how far the sketch has to move to be at the matching place
     * @param score from 0 for nothing alike to 1 for everything
     */
    public record Match(long seed, int moveX, int moveZ, double score) {
    }

    private record Probe(Stroke stroke, int middle, int left, int right, double weight) {
    }
}
