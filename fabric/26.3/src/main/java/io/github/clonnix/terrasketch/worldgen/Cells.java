package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.InterpolatedFunction;

/** A formula that is only calculated at the corners of cells, and blended in between. */
record Cells(DensityFunction input, int width, int height) {
    /** Null for every other kind of formula. */
    static Cells of(DensityFunction function) {
        return function instanceof InterpolatedFunction cells ? new Cells(cells.input(), cells.cellSizeXz(), cells.cellSizeY()) : null;
    }
}
