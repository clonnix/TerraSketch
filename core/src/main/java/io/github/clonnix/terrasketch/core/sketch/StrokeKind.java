package io.github.clonnix.terrasketch.core.sketch;

/** What a stroke asks for. */
public enum StrokeKind {
    LAND(1200, 0, 0, 75),
    HILLS(900, 0, 0, 100),
    BIOME(600, 0, 0, 0),
    SEA(1200, 0, 0, 45),
    MOUNTAINS(760, 0, 0, 180),
    CANYON(60, 40, 60, 70),
    RIVER(30, 60, 0, 56),
    STRUCTURE(300, 0, 0, 0);

    private final Stroke.Shape standard;
    private final int height;

    StrokeKind(double width, double edge, int depth, int height) {
        this.standard = new Stroke.Shape(width, edge, depth, 0, null);
        this.height = height;
    }

    /** What new strokes of this kind start with. */
    public Stroke.Shape standard() {
        return this.standard;
    }

    /** The height that new points of this kind start with. */
    public int standardHeight() {
        return this.height;
    }

    /** Whether it follows a line. The others can also be a single round spot. */
    public boolean isLine() {
        return this == CANYON || this == RIVER;
    }

    public boolean isWater() {
        return this == RIVER || this == SEA;
    }

    public boolean hasHeights() {
        return this != BIOME && this != STRUCTURE;
    }

    /** Whether {@link Stroke.Shape#edge} means something. */
    public boolean hasEdge() {
        return this.isLine();
    }
}
