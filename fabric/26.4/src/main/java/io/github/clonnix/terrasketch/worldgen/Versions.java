package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

/** Small things that 26.3 and 26.4 do not have in common. */
final class Versions {
    private Versions() {
    }

    static RandomState open(HolderGetter<NormalNoise> noises, long seed, ChunkGenerator generator, LevelHeightAccessor bounds) {
        return RandomState.createForGenerator(noises, seed, generator, bounds);
    }

    /** The game would keep the result for as long as the world is open, but formulas that remember places are only used once. */
    static DensitySampler compile(RandomState state, DensityFunction function) {
        DensitySampler sampler = state.getSampler(function);
        state.densityFunctionCompiler.samplers.remove(function);
        return sampler;
    }

    /** Lets the game use one formula wherever it wants to use another one. */
    static void teach(RandomState state, DensityFunction function, DensityFunction instead) {
        state.densityFunctionCompiler.samplers.put(function, state.getSampler(instead));
    }
}
