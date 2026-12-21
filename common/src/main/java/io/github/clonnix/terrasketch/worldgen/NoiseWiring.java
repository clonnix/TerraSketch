package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;

/**
 * Gives the formulas of a generator the noise of a seed. The game does this as well, but optimization mods can replace
 * its result with compiled code that cannot be taken apart anymore. This starts over from the original formulas.
 */
final class NoiseWiring implements DensityFunction.Visitor {
    private static final ResourceLocation TERRAIN = ResourceLocation.withDefaultNamespace("terrain");

    private final RandomState random;
    private final PositionalRandomFactory positions;

    private NoiseWiring(NoiseGeneratorSettings settings, RandomState random, long seed) {
        this.random = random;
        this.positions = settings.getRandomSource().newInstance(seed).forkPositional();
    }

    /** Only for generators that use the modern random source, which is every one except for old-style dimensions. */
    static DensityFunction finalDensity(NoiseGeneratorSettings settings, RandomState random, long seed) {
        if (settings.useLegacyRandomSource()) {
            throw new UnsupportedOperationException("Legacy random source");
        }

        return settings.noiseRouter().finalDensity().mapAll(new NoiseWiring(settings, random, seed));
    }

    @Override
    public DensityFunction.NoiseHolder visitNoise(DensityFunction.NoiseHolder holder) {
        return new DensityFunction.NoiseHolder(holder.noiseData(),
                this.random.getOrCreateNoise(holder.noiseData().unwrapKey().orElseThrow()));
    }

    @Override
    public DensityFunction apply(DensityFunction function) {
        if (function instanceof BlendedNoise noise) {
            RandomSource source = this.positions.fromHashOf(TERRAIN);
            return noise.withNewRandom(source);
        }

        return function;
    }
}
