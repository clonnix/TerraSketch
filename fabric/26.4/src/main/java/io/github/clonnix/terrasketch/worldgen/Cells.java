package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.op.upscale.UpscaleFunction;

/** A formula that is only calculated at the corners of cells, and blended in between. */
record Cells(DensityFunction input, int width, int height) {
    /** Null for every other kind of formula, and for ways of blending that are not simple. */
    static Cells of(DensityFunction function) {
        return function instanceof UpscaleFunction cells && cells.x().equals(cells.z())
                && cells.x().mode() == UpscaleFunction.Mode.INTERPOLATE_LINEAR && cells.y().mode() == UpscaleFunction.Mode.INTERPOLATE_LINEAR
                ? new Cells(cells.input(), cells.x().cellSize(), cells.y().cellSize()) : null;
    }
}
