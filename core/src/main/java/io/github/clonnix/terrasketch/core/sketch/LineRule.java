package io.github.clonnix.terrasketch.core.sketch;

/** What the line between the points of a stroke asks for. */
public enum LineRule {
    /** It is mostly there to connect the points. */
    LOOSE(0.6, 0.0),
    /** Everything along it should be like the points, and that counts more than anything else. */
    COUNTS(0.3, 0.5),
    /** The same, and worlds with a gap in it are skipped. */
    STRICT(0.3, 0.5);

    private final double points;
    private final double line;

    LineRule(double points, double line) {
        this.points = points;
        this.line = line;
    }

    /** Which part of the score belongs to the points. */
    double pointsPart() {
        return this.points;
    }

    /** Which part of the score belongs to the places along the line. What is left is for its shape. */
    double linePart() {
        return this.line;
    }

    public boolean isWhole() {
        return this != LOOSE;
    }
}
