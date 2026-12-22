package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.core.HolderGetter;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.Noises;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;
import net.minecraft.world.level.levelgen.synth.BlendedNoise;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Gives the formulas of a generator the noise of a seed. The game does this as well, but optimization mods can replace
 * its result with compiled code that cannot be taken apart anymore. This starts over from the original formulas.
 */
final class NoiseWiring implements DensityFunction.Visitor {
    private static final ResourceLocation TERRAIN = ResourceLocation.withDefaultNamespace("terrain");

    private final HolderGetter<NormalNoise.NoiseParameters> parameters;
    private final PositionalRandomFactory positions;
    private final long seed;
    private final Map<Object, Object> seeded = new IdentityHashMap<>();
    private final Map<ResourceKey<NormalNoise.NoiseParameters>, NormalNoise> noises = new HashMap<>();

    NoiseWiring(NoiseGeneratorSettings settings, HolderGetter<NormalNoise.NoiseParameters> parameters, long seed) {
        if (settings.useLegacyRandomSource()) {
            throw new UnsupportedOperationException("Legacy random source");
        }

        this.seed = seed;
        this.parameters = parameters;
        this.positions = settings.getRandomSource().newInstance(seed).forkPositional();
    }

    /** Only for generators that use the modern random source, which is every one except for old-style dimensions. */
    static NoiseRouter router(NoiseRouter router, NoiseGeneratorSettings settings, HolderGetter<NormalNoise.NoiseParameters> parameters, long seed) {
        return new NoiseWiring(settings, parameters, seed).wire(router);
    }

    NoiseRouter wire(NoiseRouter router) {
        return OriginalFormulas.map(router, this::wire);
    }

    DensityFunction wire(DensityFunction function) {
        return this.withSeed(function.mapAll(this));
    }

    private DensityFunction withSeed(DensityFunction function) {
        return Lithostitched.isInstalled() ? Lithostitched.withSeed(function, this.seed, this.seeded) : function;
    }

    @Override
    public DensityFunction.NoiseHolder visitNoise(DensityFunction.NoiseHolder holder) {
        ResourceKey<NormalNoise.NoiseParameters> key = holder.noiseData().unwrapKey().orElseThrow();
        // Has to go through this method of the game, because Tectonic changes which noise gets which seed in there.
        return new DensityFunction.NoiseHolder(holder.noiseData(),
                this.noises.computeIfAbsent(key, missing -> Noises.instantiate(this.parameters, this.positions, missing)));
    }

    @Override
    public DensityFunction apply(DensityFunction function) {
        if (function instanceof BlendedNoise noise) {
            RandomSource source = this.positions.fromHashOf(TERRAIN);
            return noise.withNewRandom(source);
        }

        return this.withSeed(function);
    }
}
