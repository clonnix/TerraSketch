package io.github.clonnix.terrasketch.core.sketch;

/** What a stroke draws. Later kinds are drawn over earlier ones, so a river cuts through mountains. */
public enum StrokeKind {
    LAND(1200, 400, 70, 95),
    HILLS(900, 300, 75, 120),
    BIOME(600, 60, 0, 0),
    SEA(1200, 300, 30, 45),
    MOUNTAINS(900, 0, 140, 230),
    CANYON(60, 40, 66, 130),
    RIVER(30, 60, 52, 56);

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
        return this != BIOME;
    }

    /** Whether {@link Stroke.Shape#edge} means something. Mountains get their slopes from their own shape. */
    public boolean hasEdge() {
        return this != MOUNTAINS;
    }
}
