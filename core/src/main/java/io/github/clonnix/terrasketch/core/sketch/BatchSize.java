package io.github.clonnix.terrasketch.core.sketch;

/**
 * Chooses how many seeds a graphics card gets at once. Every turn has a fixed price, such as waiting for the game to draw,
 * and that says nothing about how many seeds are fine. So this learns the price of a seed apart from the price of a turn.
 */
public final class BatchSize {
    /** What older turns are still worth after a new one. */
    private static final double MEMORY = 0.9;
    /** The card cannot draw during a turn, so these are the usual and the longest time for the seeds of one, in seconds. */
    private static final double USUAL = 0.006;
    private static final double LONGEST = 0.016;
    private static final double LARGEST_STEP = 2.0;

    private final int fewest;
    private final int most;
    private double size;
    private boolean small;
    private double weight;
    private double seeds;
    private double seconds;
    private double squares;
    private double products;

    public BatchSize(int first, int fewest, int most) {
        this.fewest = Math.min(fewest, most);
        this.most = most;
        this.size = Math.clamp(first, this.fewest, most);
    }

    /** Every second batch is smaller, because comparing the two shows what a seed costs. */
    public int next() {
        this.small = !this.small;
        return Math.max(1, (int) (this.small ? this.size * 0.6 : this.size));
    }

    /** @param time how long a batch kept the card busy, in seconds */
    public void add(int count, double time) {
        this.weight = this.weight * MEMORY + 1.0;
        this.seeds = this.seeds * MEMORY + count;
        this.seconds = this.seconds * MEMORY + time;
        this.squares = this.squares * MEMORY + (double) count * count;
        this.products = this.products * MEMORY + count * time;

        double perSeed = this.perSeed();
        double wanted = Math.clamp(this.perTurn() * 2.0, USUAL, LONGEST) / perSeed;
        this.size = Math.clamp(Math.clamp(wanted, this.size / LARGEST_STEP, this.size * LARGEST_STEP), this.fewest, this.most);
    }

    /** Seconds for a seed. When the sizes hardly say anything about it, it is taken to be a small part of the whole time. */
    public double perSeed() {
        double spread = this.squares - this.seeds * this.seeds / this.weight;
        double slope = spread <= 0.0 ? 0.0 : (this.products - this.seeds * this.seconds / this.weight) / spread;
        double average = this.seconds / this.seeds;
        return Math.clamp(slope, average * 0.05, average);
    }

    /** Seconds that a turn takes on top of its seeds. */
    public double perTurn() {
        return Math.max(0.0, (this.seconds - this.seeds * this.perSeed()) / this.weight);
    }

    public int usual() {
        return (int) this.size;
    }
}
