package io.github.clonnix.terrasketch.core.mesh;

/** The sides of a block that can be seen from above ground, with the same light as in the game. */
public enum Side {
    UP(0, 0, 1.0F),
    NORTH(0, -1, 0.8F),
    SOUTH(0, 1, 0.8F),
    WEST(-1, 0, 0.6F),
    EAST(1, 0, 0.6F);

    static final Side[] WALLS = {NORTH, SOUTH, WEST, EAST};

    private final int stepX;
    private final int stepZ;
    private final float light;

    Side(int stepX, int stepZ, float light) {
        this.stepX = stepX;
        this.stepZ = stepZ;
        this.light = light;
    }

    public int stepX() {
        return this.stepX;
    }

    public int stepZ() {
        return this.stepZ;
    }

    public float light() {
        return this.light;
    }
}
