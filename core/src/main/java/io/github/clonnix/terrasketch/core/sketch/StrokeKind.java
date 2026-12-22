package io.github.clonnix.terrasketch.core.sketch;

/** What a stroke asks for. */
public enum StrokeKind {
    LAND(1200, 0, 64, 95),
    HILLS(900, 0, 75, 120),
    BIOME(600, 0, 0, 0),
    SEA(1200, 0, 30, 60),
    MOUNTAINS(900, 0, 140, 230),
    CANYON(60, 40, 66, 130),
    RIVER(30, 60, 50, 61),
    STRUCTURE(300, 0, 0, 0);

    private final Stroke.Shape standard;

    StrokeKind(double width, double edge, int low, int high) {
        this.standard = new Stroke.Shape(width, edge, low, high, null);
    }

    /** What new strokes of this kind start with. */
    public Stroke.Shape standard() {
        return this.standard;
    }

    /** Whether it follows a line. The others can also be a single round spot. */
    public boolean isLine() {
        return this == CANYON || this == RIVER;
    }

    public boolean hasHeights() {
        return this != BIOME && this != STRUCTURE;
    }

    /** Whether {@link Stroke.Shape#edge} means something. */
    public boolean hasEdge() {
        return this.isLine();
    }
}
