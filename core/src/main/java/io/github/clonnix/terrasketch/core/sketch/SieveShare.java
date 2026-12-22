package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayDeque;

/**
 * Decides how many seeds get through the sieve of a graphics card. A strict sieve saves a lot of time, but also loses good
 * seeds, and how many depends on the terrain and the drawing. So some batches go through it whole. Where the good seeds of
 * those had ended up in the sieve tells what every strictness would find in the same time.
 */
public final class SieveShare {
    /** Scores of the sieve go from 0 to {@link #SCORES}, and are counted in this many groups. */
    public static final int GROUPS = 1024;
    public static final int SCORES = 65536;
    private static final int GROUP = SCORES / GROUPS;

    /** What to do until enough is known. */
    private static final double FIRST = 0.15;
    private static final double SMALLEST = 0.03;
    private static final double LARGEST = 0.7;
    private static final double STEP = 1.15;
    private static final int FEWEST_FINDS = 20;
    private static final int MOST_FINDS = 200;
    /** What older batches are still worth after a new one. */
    private static final double MEMORY = 0.98;
    /** One in this many batches goes through whole, and fewer as soon as enough is known. */
    private static final int OFTEN = 8;
    private static final int RARELY = 64;

    private final double[] counts = new double[GROUPS];
    private final ArrayDeque<Integer> finds = new ArrayDeque<>();
    private double siftedSeeds;
    private double siftedTime;
    private double lookedSeeds;
    private double lookedTime;
    private double share = FIRST;
    private double kept = 1.0;
    private int turn;

    /** Whether the next batch should go through whole, to learn from it. */
    public boolean isNextWhole() {
        return this.siftedSeeds == 0.0 || this.turn++ % (this.finds.size() < MOST_FINDS / 2 ? OFTEN : RARELY) == 0;
    }

    /**
     * @param scores  how many seeds have a score of each group
     * @param sifting how long the sieve took, in seconds
     * @param looked  how many seeds were looked at after that
     * @param looking how long that took
     */
    public void add(int[] scores, double sifting, int looked, double looking) {
        double seeds = 0.0;

        for (int i = 0; i < GROUPS; i++) {
            this.counts[i] = this.counts[i] * MEMORY + scores[i];
            seeds += scores[i];
        }

        this.siftedSeeds = this.siftedSeeds * MEMORY + seeds;
        this.siftedTime = this.siftedTime * MEMORY + sifting;
        this.lookedSeeds = this.lookedSeeds * MEMORY + looked;
        this.lookedTime = this.lookedTime * MEMORY + looking;
        this.choose();
    }

    /** A good seed of a batch that went through whole, with the score that the sieve gave it. */
    public void addFind(int score) {
        this.finds.addLast(score);

        if (this.finds.size() > MOST_FINDS) {
            this.finds.removeFirst();
        }
    }

    private void choose() {
        if (this.finds.size() < FEWEST_FINDS || this.lookedSeeds <= 0.0 || this.siftedSeeds <= 0.0) {
            return;
        }

        double sift = this.siftedTime / this.siftedSeeds;
        double look = this.lookedTime / this.lookedSeeds;
        // The part of all seeds that has to get through for each find to be one of them.
        double[] ranks = this.finds.stream().mapToDouble(this::partAbove).sorted().toArray();
        double best = 1.0 / Math.max(1.0e-12, look);
        this.share = 1.0;
        this.kept = 1.0;

        for (double next = SMALLEST; next <= LARGEST; next *= STEP) {
            int through = 0;

            while (through < ranks.length && ranks[through] <= next) {
                through++;
            }

            double part = (double) through / ranks.length;
            double value = part / (sift + next * look);

            if (value > best) {
                best = value;
                this.share = next;
                this.kept = part;
            }
        }
    }

    /** The part of the seeds with this score or a better one. */
    private double partAbove(int score) {
        double above = 0.0;

        for (int i = GROUPS - 1; i >= Math.min(GROUPS - 1, score / GROUP); i--) {
            above += this.counts[i];
        }

        return above / this.siftedSeeds;
    }

    /** The lowest score that gets through. */
    public int needed() {
        double above = 0.0;

        for (int i = GROUPS - 1; i > 0; i--) {
            above += this.counts[i];

            if (above > this.share * this.siftedSeeds) {
                // A group with too many seeds stays out, unless nothing would be left.
                return Math.min(GROUPS - 1, above - this.counts[i] > 0.0 ? i + 1 : i) * GROUP;
            }
        }

        return 0;
    }

    /** Whether the sieve finds more than looking at every seed. */
    public boolean helps() {
        return this.share < 1.0;
    }

    /** How many seeds get through, from 0 to 1. */
    public double share() {
        return this.share;
    }

    /** How many of the good seeds get through, as far as it is known. */
    public double kept() {
        return this.kept;
    }
}
