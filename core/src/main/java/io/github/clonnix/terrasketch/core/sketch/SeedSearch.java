package io.github.clonnix.terrasketch.core.sketch;

import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

/**
 * Tries random seeds until one looks enough like a sketch. It only reads worlds and never changes them.
 *
 * <p>Most seeds are dropped after a rough look, and only the most promising ones are compared precisely.
 */
public final class SeedSearch implements AutoCloseable {
    /** One in this many seeds gets a precise look. */
    private static final int SELECTION = 20;
    /** One in this many seeds is also looked at when it misses a strict point, as long as none has them all. */
    private static final int LENIENT = 8;
    private static final int SMALLEST_MOVE = 8;

    private final Sketch sketch;
    private final Worlds worlds;
    private final Wishes wishes;
    private final RoughLook roughLook;
    private final double cutoff;
    private final boolean needsStructures;
    private final Consumer<Throwable> onError;

    private final AtomicReference<Match> best = new AtomicReference<>();
    private final LongAdder tried = new LongAdder();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final RoughScores strictScores = new RoughScores();
    private final RoughScores lenientScores = new RoughScores();
    private final long start = System.nanoTime();

    /** @param cutoff the search ends by itself as soon as a world is at least this much alike, from 0 to 1 */
    public SeedSearch(Sketch sketch, int seaLevel, double cutoff, Worlds worlds, int threads, Consumer<Throwable> onError) {
        this.sketch = sketch;
        this.worlds = worlds;
        this.wishes = new Wishes(sketch, seaLevel);
        this.roughLook = new RoughLook(sketch, seaLevel);
        this.cutoff = cutoff;
        this.onError = onError;
        this.needsStructures = sketch.strokes().stream().anyMatch(stroke -> stroke.kind() == StrokeKind.STRUCTURE);

        for (int i = 0; i < threads; i++) {
            Thread thread = new Thread(this::run, "TerraSketch Seed Search " + (i + 1));
            thread.setDaemon(true);
            // Uses every core, but always lets the game go first.
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.start();
        }
    }

    private void run() {
        SplittableRandom random = new SplittableRandom(System.nanoTime() ^ Thread.currentThread().threadId() * 0x9E3779B97F4A7C15L);

        try {
            while (!this.stopped.get()) {
                Match known = this.best.get();
                boolean lenient = this.roughLook.hasRequired() && (known == null || !known.complete) && random.nextInt(LENIENT) == 0;
                this.trySeed(random.nextLong(), lenient);
            }
        } catch (Throwable error) {
            if (!this.stopped.getAndSet(true)) {
                this.onError.accept(error);
            }
        }
    }

    private void trySeed(long seed, boolean lenient) {
        World world = this.worlds.open(seed);
        RoughScores scores = lenient ? this.lenientScores : this.strictScores;
        Match rough = this.roughLook.look(seed, world, scores.needed(), lenient);

        if (rough != null) {
            this.lookPrecisely(world, rough, lenient);
        }

        scores.add(rough != null);
        this.tried.increment();
    }

    /** Compares exactly, and moves the sketch around in ever smaller steps to where it fits best. */
    private void lookPrecisely(World world, Match rough, boolean lenient) {
        Match known = this.best.get();

        if (known != null && known.complete && lenient) {
            return;
        }

        // A world that has all strict points always beats one that does not.
        double record = known == null || known.complete == lenient ? 0.0 : known.score;
        int moveX = rough.moveX;
        int moveZ = rough.moveZ;
        // Moving it a little usually helps, so places that are nearly as good as the record get a chance.
        double score = this.wishes.score(world, moveX, moveZ, record * 0.75, false, lenient);

        if (score != Wishes.RULED_OUT && score < record * 0.75) {
            return;
        }

        for (int distance = this.roughLook.step() / 2; distance >= SMALLEST_MOVE && !this.stopped.get(); distance /= 2) {
            for (int direction = 0; direction < 4; direction++) {
                int nextX = moveX + (direction == 0 ? distance : direction == 1 ? -distance : 0);
                int nextZ = moveZ + (direction == 2 ? distance : direction == 3 ? -distance : 0);
                double next = this.wishes.score(world, nextX, nextZ, score, false, lenient);

                if (next > score) {
                    score = next;
                    moveX = nextX;
                    moveZ = nextZ;
                }
            }
        }

        if (score > record && this.needsStructures) {
            score = this.wishes.score(world, moveX, moveZ, record, true, lenient);
        }

        if (!this.stopped.get() && score > record) {
            Match match = new Match(rough.seed, moveX, moveZ, score, !lenient);
            Match winner = this.best.accumulateAndGet(match, (a, b) -> a == null || b.isBetterThan(a) ? b : a);

            if (winner.complete && winner.score >= this.cutoff - 1.0e-9) {
                this.stopped.set(true);
            }
        }
    }

    /** The best world so far, or null before the first one is done. */
    public Match best() {
        return this.best.get();
    }

    /** Looks up what is at every point in a world that was found. Takes a moment, so not for the render thread. */
    public List<StrokeReport> report(Match match) {
        return this.wishes.report(this.sketch, this.worlds.open(match.seed), match.moveX, match.moveZ);
    }

    public long triedSeeds() {
        return this.tried.sum();
    }

    public double seconds() {
        return (System.nanoTime() - this.start) / 1.0e9;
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
     * @param moveX    how far the sketch has to move to be at the matching place
     * @param score    from 0 for nothing alike to 1 for everything
     * @param complete whether all strict points are there
     */
    public record Match(long seed, int moveX, int moveZ, double score, boolean complete) {
        private boolean isBetterThan(Match other) {
            return this.complete == other.complete ? this.score > other.score : this.complete;
        }
    }

    /**
     * How much one stroke is alike, and what is at each of its points.
     *
     * @param profile the heights along the line, evenly spread between the first and the last point
     */
    public record StrokeReport(double score, List<PointReport> points, List<Integer> profile) {
        public StrokeReport {
            points = List.copyOf(points);
            profile = List.copyOf(profile);
        }
    }

    /** @param right whether it is within everything that the point allows */
    public record PointReport(int height, boolean right) {
    }

    /**
     * Learns which rough score only one in {@link #SELECTION} worlds reaches. Knowing it beforehand saves most of the
     * work, because a place that cannot reach it is dropped halfway. When hardly any world has all strict points, it
     * goes down until every world that does is looked at.
     */
    private static final class RoughScores {
        private static final double SPEED = 0.03;
        /** Learns faster in the beginning, or a slow modpack would look at every world precisely for minutes. */
        private static final double FIRST_SPEED = 0.4;
        private volatile double needed;
        private int count;

        private double needed() {
            return this.needed;
        }

        private synchronized void add(boolean reached) {
            double speed = Math.max(SPEED, FIRST_SPEED / (1.0 + this.count++ * 0.5));
            this.needed = Math.clamp(this.needed + (reached ? speed * (1.0 - 1.0 / SELECTION) : -speed / SELECTION), -0.001, 1.0);
        }
    }
}
