package io.github.clonnix.terrasketch.core.sketch;

/** How sure it has to be that a point of a drawing is in the world. */
public enum Strictness {
    /** Nice to have. */
    MAYBE(0.35, 45, 350),
    /** Counts, but a world can still miss it. */
    CLOSE(1.0, 30, 240),
    /** Worlds that miss it are skipped. */
    STRICT(1.5, 15, 140),
    /** Worlds that miss it are skipped, and there is almost no room for error. */
    EXACT(2.0, 5, 60);

    private final double weight;
    private final int heightOff;
    private final int placeOff;

    Strictness(double weight, int heightOff, int placeOff) {
        this.weight = weight;
        this.heightOff = heightOff;
        this.placeOff = placeOff;
    }

    public boolean isRequired() {
        return this == STRICT || this == EXACT;
    }

    double weight() {
        return this.weight;
    }

    /** How many blocks the height may be off, unless the player chooses something else. */
    public int heightOff() {
        return this.heightOff;
    }

    /** How many blocks away it may be, unless the player chooses something else. */
    public int placeOff() {
        return this.placeOff;
    }
}
