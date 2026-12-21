package io.github.clonnix.terrasketch.core.terrain;

/** Everything about one spot of the surface except its height, packed into a long so tiles stay small. */
public final class Surface {
    private static final Ground[] GROUNDS = Ground.values();
    private static final long TREES = 1L << 28;
    private static final long CONIFERS = 1L << 29;

    private Surface() {
    }

    /** @param tint the color that is mixed with the texture of grass or water, as 0xRRGGBB */
    public static long of(Ground ground, int tint) {
        return tint & 0xFFFFFF | (long) ground.ordinal() << 24;
    }

    /** @param leaves the color that is mixed with the texture of leaves, as 0xRRGGBB */
    public static long withTrees(long surface, int leaves, boolean conifers) {
        return surface | TREES | (conifers ? CONIFERS : 0L) | (long) (leaves & 0xFFFFFF) << 32;
    }

    public static Ground ground(long surface) {
        return GROUNDS[(int) (surface >> 24) & 0xF];
    }

    public static int tint(long surface) {
        return (int) surface & 0xFFFFFF;
    }

    public static boolean hasTrees(long surface) {
        return (surface & TREES) != 0L;
    }

    public static boolean hasConifers(long surface) {
        return (surface & CONIFERS) != 0L;
    }

    public static int leaves(long surface) {
        return (int) (surface >> 32) & 0xFFFFFF;
    }
}
