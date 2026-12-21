package io.github.clonnix.terrasketch.core.tile;

/**
 * Stands in for trees that are too far away to generate. They are about as dense and tall as real forests, but not at
 * the same places.
 */
final class Trees {
    private static final int SPACING = 7;
    private static final double CROWN = 2.6;

    private Trees() {
    }

    /** How far leaves rise above the ground, or zero next to trees. */
    static int height(int x, int z, int cell, boolean conifers) {
        // Wide cells hold several trees, so most of them are covered.
        if (cell >= 8) {
            int random = hash(x, z);
            return (random & 7) == 0 ? 0 : 5 + (random >> 3 & 3);
        }

        int column = Math.floorDiv(x, SPACING);
        int row = Math.floorDiv(z, SPACING);
        int best = 0;

        for (int i = 0; i < 9; i++) {
            int treeColumn = column + i % 3 - 1;
            int treeRow = row + i / 3 - 1;
            int random = hash(treeColumn, treeRow);
            double dx = treeColumn * SPACING + (random & 7) * 0.8 - x;
            double dz = treeRow * SPACING + (random >> 3 & 7) * 0.8 - z;
            double distance = Math.sqrt(dx * dx + dz * dz);

            if (distance < CROWN) {
                int tall = (conifers ? 8 : 5) + (random >> 6 & 3);
                best = Math.max(best, tall - (int) (distance * (conifers ? 2.0 : 0.7)));
            }
        }

        return best;
    }

    private static int hash(int x, int z) {
        int value = x * 0x27D4EB2D ^ z * 0x165667B1;
        value = (value ^ value >>> 15) * 0x85EBCA6B;
        return (value ^ value >>> 13) >>> 8;
    }
}
