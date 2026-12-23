package io.github.clonnix.terrasketch.core.sketch;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.SplittableRandom;
import java.util.TreeSet;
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
    /** Graphics drivers compile programs on the thread that asks for it, and need a lot more room than Java does. */
    private static final long BULK_STACK = 64L << 20;
    private static final int SMALLEST_MOVE = 8;
    /** Scouts already move the sketch to about the right place, so this is how far it can still be off. */
    private static final int SETTLED = 16;
    /** Moving the sketch by up to {@link #SETTLED} and then by less gains no more than this for 99 of 100 worlds. */
    private static final double GAIN = 0.15;
    /** The same for only moving it by up to half of that. */
    private static final double LAST_GAIN = 0.08;

    private final Sketch sketch;
    private final Worlds worlds;
    private final Wishes wishes;
    private final RoughLook roughLook;
    private final double cutoff;
    private final boolean needsStructures;
    private final Consumer<Throwable> onError;

    private final AtomicReference<Match> best = new AtomicReference<>();
    private final LongAdder tried = new LongAdder();
    private final LongAdder triedInBulk = new LongAdder();
    private final int threads;
    private volatile boolean bulkRuns;
    private volatile boolean bulkPrepares;
    /** When the graphics card was ready, because preparing it says nothing about its speed. */
    private volatile long bulkStart;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final RoughScores strictScores = new RoughScores();
    private final RoughScores lenientScores = new RoughScores();
    /** The same for looks that also know about biomes and structures. */
    private final RoughScores strictDetails = new RoughScores();
    private final RoughScores lenientDetails = new RoughScores();
    /** What a graphics card found. The lenient ones only count as long as there is nothing better. */
    private final Finds strictFinds = new Finds();
    private final Finds lenientFinds = new Finds();
    private final long start = System.nanoTime();

    /** @param cutoff the search ends by itself as soon as a world is at least this much alike, from 0 to 1 */
    public SeedSearch(Sketch sketch, int seaLevel, double cutoff, Worlds worlds, int threads, Consumer<Throwable> onError) {
        this.sketch = sketch;
        this.worlds = worlds;
        this.wishes = new Wishes(sketch, seaLevel);
        this.roughLook = new RoughLook(sketch, seaLevel);
        this.cutoff = cutoff;
        this.threads = threads;
        this.onError = onError;
        this.needsStructures = sketch.strokes().stream().anyMatch(stroke -> stroke.kind() == StrokeKind.STRUCTURE);

        for (int i = 0; i < threads; i++) {
            Thread thread = new Thread(this::run, "TerraSketch Seed Search " + (i + 1));
            thread.setDaemon(true);
            // Uses every core, but always lets the game go first.
            thread.setPriority(Thread.MIN_PRIORITY);
            thread.start();
        }

        if (this.roughLook.needsMoreThanHeights()) {
            // Nearly every seed would look promising.
            return;
        }

        this.bulkPrepares = true;
        Thread thread = new Thread(null, this::runBulk, "TerraSketch Graphics Search", BULK_STACK);
        thread.setDaemon(true);
        thread.start();
    }

    /** Fills the lists of finds, which the other threads go through. Without it, those look for themselves. */
    private void runBulk() {
        SplittableRandom random = new SplittableRandom(System.nanoTime());

        try (BulkScout scout = this.worlds.openBulkScout(this.roughLook.layout())) {
            if (scout == null) {
                return;
            }

            this.bulkStart = System.nanoTime();
            this.bulkRuns = true;

            for (int turn = 0; !this.stopped.get(); turn++) {
                boolean lenient = this.wantsLenient() && turn % LENIENT == 0;
                Finds finds = lenient ? this.lenientFinds : this.strictFinds;
                List<Match> found = scout.look(random.nextLong(), finds.needed(), lenient);
                finds.add(found);
                this.tried.add(scout.lastSeeds());
                this.triedInBulk.add(scout.lastSeeds());
            }
        } catch (Throwable error) {
            // The search goes on without it.
            this.onError.accept(error);
        } finally {
            this.bulkPrepares = false;
            this.bulkRuns = false;
        }
    }

    private boolean wantsLenient() {
        Match known = this.best.get();
        return this.roughLook.hasRequired() && (known == null || !known.complete);
    }

    private Match takeFind() {
        Match find = this.strictFinds.take();
        return find != null || !this.wantsLenient() ? find : this.lenientFinds.take();
    }

    private void run() {
        SplittableRandom random = new SplittableRandom(System.nanoTime() ^ Thread.currentThread().threadId() * 0x9E3779B97F4A7C15L);

        try {
            Scout scout = this.worlds.openScout(this.roughLook.layout());

            if (scout != null) {
                this.follow(scout, random);
                return;
            }

            while (!this.stopped.get()) {
                boolean lenient = this.wantsLenient() && random.nextInt(LENIENT) == 0;
                this.trySeed(random.nextLong(), lenient);
            }
        } catch (Throwable error) {
            if (!this.stopped.getAndSet(true)) {
                this.onError.accept(error);
            }
        }
    }

    /** Lets a scout look at the seeds, and only compares the ones that it finds. */
    private void follow(Scout scout, SplittableRandom random) {
        Match[] found = new Match[scout.seedsPerLook()];
        long lookingTime = 0L;
        long findsTime = 0L;
        long looked = 0L;

        while (!this.stopped.get()) {
            // Only comparing is worth it when the graphics card looks at a lot more seeds than all threads could.
            double ownSpeed = looked * 1.0e9 / Math.max(1L, lookingTime) * this.threads;
            boolean mayTake = looked > 0L && (findsTime <= lookingTime || this.bulkPerSecond() > ownSpeed * 2.0);
            Match find = mayTake ? this.takeFind() : null;

            if (find != null) {
                long taken = System.nanoTime();
                this.compare(scout.settle(find), 0.0, !find.complete);
                findsTime += System.nanoTime() - taken;
                continue;
            }

            boolean lenient = this.wantsLenient() && random.nextInt(LENIENT) == 0;
            RoughScores scores = lenient ? this.lenientScores : this.strictScores;
            long before = System.nanoTime();
            int count = scout.look(random.nextLong(), scores.needed(), lenient, found);
            long between = System.nanoTime();

            // The best ones first. When looking found too many, the others are not worth the time.
            Arrays.sort(found, 0, count, Comparator.comparingDouble(match -> -match.score));

            for (int i = 0; i < count && !this.stopped.get() && System.nanoTime() - between <= (between - before) * 2; i++) {
                this.compare(found[i], scores.needed(), lenient);
            }

            scores.balance(between - before, System.nanoTime() - between);
            lookingTime += System.nanoTime() - before;
            looked += found.length;
            this.tried.add(found.length);
        }
    }

    /** Compares a world that a scout found. */
    private void compare(Match found, double needed, boolean lenient) {
        World world = this.worlds.open(found.seed);

        if (!this.roughLook.hasMoreThanHeights()) {
            this.lookPrecisely(world, found, SETTLED);
            return;
        }

        if (!this.roughLook.needsMoreThanHeights()) {
            RoughScores scores = lenient ? this.lenientDetails : this.strictDetails;
            Match detailed = this.roughLook.lookAround(found, world, scores.needed());
            scores.add(detailed != null);

            if (detailed != null) {
                this.lookPrecisely(world, detailed, detailed.moveX == found.moveX && detailed.moveZ == found.moveZ ? SETTLED : this.roughLook.step() / 2);
            }

            return;
        }

        // Scouts do not know about biomes and structures, so they only sort out seeds that miss a strict point.
        Match rough = this.roughLook.look(found.seed, world, needed, lenient);

        if (rough != null) {
            this.lookPrecisely(world, rough, this.roughLook.step() / 2);
        }
    }

    private void trySeed(long seed, boolean lenient) {
        World world = this.worlds.open(seed);
        RoughScores scores = lenient ? this.lenientScores : this.strictScores;
        Match rough = this.roughLook.look(seed, world, scores.needed(), lenient);

        if (rough != null) {
            this.lookPrecisely(world, rough, this.roughLook.step() / 2);
        }

        scores.add(rough != null);
        this.tried.increment();
    }

    /** Compares exactly, and moves the sketch around in ever smaller steps to where it fits best. */
    private void lookPrecisely(World whole, Match rough, int distance) {
        World world = whole.surface();
        Match known = this.best.get();
        // A world that has all strict points always beats one that does not.
        double record = known == null || !known.complete ? 0.0 : known.score;
        int moveX = rough.moveX;
        int moveZ = rough.moveZ;
        // Moving it a little usually helps, so places that are nearly as good as the record get a chance.
        double score = this.wishes.score(world, moveX, moveZ, neededFor(record, distance), false, true);

        for (int step = distance; step >= SMALLEST_MOVE && !this.stopped.get(); step /= 2) {
            if (score < neededFor(record, step)) {
                return;
            }

            for (int direction = 0; direction < 4; direction++) {
                int nextX = moveX + (direction == 0 ? step : direction == 1 ? -step : 0);
                int nextZ = moveZ + (direction == 2 ? step : direction == 3 ? -step : 0);
                double next = this.wishes.score(world, nextX, nextZ, score, false, true);

                if (next > score) {
                    score = next;
                    moveX = nextX;
                    moveZ = nextZ;
                    // The opposite direction would only go back to where it was. Both of them follow each other.
                    direction |= 1;
                }
            }
        }

        if (score < record) {
            return;
        }

        Match match = this.judge(world, rough.seed, moveX, moveZ, score, false);

        // Caves and making sure that structures are there take long, so only for worlds that would be the new best one.
        if (world != whole && !this.stopped.get() && match.isBetterThan(this.best.get())) {
            score = this.wishes.score(whole, moveX, moveZ, 0.0, false, true);
            match = this.judge(whole, rough.seed, moveX, moveZ, score, false);
        }

        // Structures take by far the longest, so they come last.
        if (this.needsStructures && !this.stopped.get() && match.isBetterThan(this.best.get())) {
            score = this.wishes.score(whole, moveX, moveZ, 0.0, true, true);
            match = this.judge(whole, rough.seed, moveX, moveZ, score, true);
        }

        if (this.stopped.get() || !match.isBetterThan(this.best.get())) {
            return;
        }

        Match winner = this.best.accumulateAndGet(match, (a, b) -> b.isBetterThan(a) ? b : a);

        if (winner.complete && winner.score >= this.cutoff - 1.0e-9) {
            this.stopped.set(true);
        }
    }

    /** The score that a world needs before the sketch is moved by a step and by everything below it. */
    private static double neededFor(double record, int step) {
        return step > SETTLED ? record * 0.75 : record - (step > SETTLED / 2 ? GAIN : LAST_GAIN);
    }

    private Match judge(World world, long seed, int moveX, int moveZ, double score, boolean confirmed) {
        return new Match(seed, moveX, moveZ, score, this.wishes.score(world, moveX, moveZ, 0.0, confirmed, false) != Wishes.RULED_OUT);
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

    /** Whether a {@link BulkScout} helps. */
    public BulkState bulkState() {
        return this.bulkRuns ? BulkState.RUNS : this.bulkPrepares ? BulkState.PREPARES : BulkState.OFF;
    }

    public enum BulkState {
        OFF,
        /** It takes a moment until it is ready. */
        PREPARES,
        RUNS
    }

    /** How many seeds the {@link BulkScout} looks at. */
    public double bulkPerSecond() {
        return this.bulkRuns ? this.triedInBulk.sum() * 1.0e9 / Math.max(1L, System.nanoTime() - this.bulkStart) : 0.0;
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

        /** Something that finds promising seeds faster than opening one world after another, or null. */
        default Scout openScout(RoughLayout layout) {
            return null;
        }

        /** Something that takes the first look at thousands of seeds at once, or null. Only asked for once. */
        default BulkScout openBulkScout(RoughLayout layout) {
            return null;
        }
    }

    /** Takes a first look at many seeds. Used by one thread. */
    public interface Scout {
        int seedsPerLook();

        /**
         * @param random  which seeds to look at
         * @param needed  only worlds with a rough score above this are interesting
         * @param lenient also accepts worlds that miss a strict point
         * @param found   gets the promising worlds
         * @return how many there are
         */
        int look(long random, double needed, boolean lenient, Match[] found);

        /** Moves the sketch to where it fits best, close to the place that a {@link BulkScout} found. */
        default Match settle(Match rough) {
            return rough;
        }
    }

    /** Takes a first look at thousands of seeds at once. It has its own thread, which also closes it. */
    public interface BulkScout extends AutoCloseable {
        /** The parameters are the same as for a {@link Scout}. */
        List<Match> look(long random, double needed, boolean lenient);

        /** How many seeds the last look was for. */
        int lastSeeds();

        @Override
        void close();
    }

    /** The terrain of one seed, used by one thread. */
    public interface World {
        /** The highest solid block. */
        int height(int blockX, int blockZ);

        /** How many places are prepared at once. */
        int PREPARED = 8;

        /**
         * Says for which places the height will probably be asked next. Some worlds are faster when they know.
         *
         * @param group  0, 1 or 2. Preparing a group again forgets what it was before.
         * @param places first {@link #PREPARED} numbers from west to east, then as many from north to south
         */
        default void prepare(int group, int[] places) {
        }

        /**
         * The same world for everything that can be seen from above. Its heights are faster and miss a few entrances of
         * caves, so what it finds has to be checked with this one. Anything that is drawn below the ground needs this one, too.
         */
        default World surface() {
            return this;
        }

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
            return other == null || (this.complete == other.complete ? this.score > other.score : this.complete);
        }
    }

    /**
     * How much one stroke is alike, and what is at each of its points.
     *
     * @param profile the heights along the line, evenly spread between the first and the last point
     * @param line    for evenly spread parts of the line whether they are right, or empty when only the points matter
     */
    public record StrokeReport(double score, List<PointReport> points, List<Integer> profile, List<Boolean> line) {
        public StrokeReport {
            points = List.copyOf(points);
            profile = List.copyOf(profile);
            line = List.copyOf(line);
        }

        public int rightParts() {
            return (int) this.line.stream().filter(right -> right).count();
        }

        /** Whether the line has at most a few small gaps. */
        public boolean hasLine() {
            return this.line.size() - this.rightParts() <= this.line.size() / Wishes.GAPS;
        }
    }

    /** @param right whether it is within everything that the point allows */
    public record PointReport(int height, boolean right) {
    }

    /**
     * Worlds that wait to be compared, the best ones first. The rough score that they need goes up as long as more are
     * found than compared, so the time goes to the best ones out of as many seeds as possible.
     */
    private static final class Finds {
        private static final int ENOUGH = 512;
        private static final double SPEED = 0.01;
        private final TreeSet<Match> waiting = new TreeSet<>(Comparator.comparingDouble(Match::score).reversed().thenComparingLong(Match::seed));
        private double needed;

        private synchronized double needed() {
            return this.needed;
        }

        private synchronized void add(List<Match> found) {
            this.waiting.addAll(found);
            double lowest = this.needed;

            while (this.waiting.size() > ENOUGH) {
                lowest = this.waiting.pollLast().score;
            }

            // Everything below the ones that had to go would only be thrown away again.
            this.needed = Math.clamp(this.waiting.size() == ENOUGH ? Math.max(lowest, this.needed) : this.waiting.size() < ENOUGH / 4 ? this.needed - SPEED : this.needed, 0.0, 1.0);
        }

        private synchronized Match take() {
            return this.waiting.pollFirst();
        }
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

        /** Gets stricter while comparing takes more time than looking, and the other way around. */
        private synchronized void balance(long looking, long comparing) {
            double part = (double) comparing / Math.max(1L, looking + comparing);
            double speed = Math.max(0.01, FIRST_SPEED / (1.0 + this.count++ * 0.2));
            this.needed = Math.clamp(this.needed + (part - 0.5) * speed, -0.001, 1.0);
        }

        private synchronized void add(boolean reached) {
            double speed = Math.max(SPEED, FIRST_SPEED / (1.0 + this.count++ * 0.5));
            this.needed = Math.clamp(this.needed + (reached ? speed * (1.0 - 1.0 / SELECTION) : -speed / SELECTION), -0.001, 1.0);
        }
    }
}
