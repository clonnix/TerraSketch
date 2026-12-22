package io.github.clonnix.terrasketch.core.sketch;

/**
 * A drawing on a coarse grid, as plain numbers for the native search.
 *
 * @param grid   the block where the grid starts, its columns and rows, and how many blocks are between them
 * @param wholes thirteen for every probe: kind, middle, left and right cell, height, how far it may be off, if it is strict,
 *               and the blocks of the middle, left and right
 * @param parts  two for every probe: the depth of a canyon and the weight
 */
public record RoughLayout(int[] grid, int[] wholes, float[] parts) {
}
