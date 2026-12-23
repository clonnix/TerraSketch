package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.TerraSketch;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;

import java.lang.reflect.Field;
import java.util.Set;

/**
 * Mods can replace biomes through the Lithostitched library, at places that noise decides. That noise belongs to the
 * seed of the running world, so every other seed gets a copy of the rules with noise of its own.
 */
final class SeededInjectors implements SeededBiomes {
    private static final String INJECTOR = "dev.worldgen.lithostitched.impl.worldgen.biomeinjector.internal.InjectorBiomeSource";

    private final BiomeSource original;
    private final SeededBiomes base;
    private final Set<DensityFunction> functions;
    private final Field delegate;
    private final Field randomState;

    @SuppressWarnings("unchecked")
    private SeededInjectors(BiomeSource original, SeededBiomes base) throws ReflectiveOperationException {
        this.original = original;
        this.base = base;
        this.delegate = Lithostitched.field(original.getClass(), "directDelegate");
        this.randomState = Lithostitched.field(original.getClass(), "randomState");
        this.functions = (Set<DensityFunction>) Lithostitched.field(original.getClass(), "densityFunctions").get(original);
        TerraSketch.LOGGER.info("Following the biome rules from Lithostitched with {} noises", this.functions.size());
    }

    static boolean isNeeded(BiomeSource source) {
        return source.getClass().getName().equals(INJECTOR);
    }

    /** The biomes below the rules. */
    static BiomeSource unwrap(BiomeSource source) {
        try {
            return (BiomeSource) source.getClass().getMethod("directDelegate").invoke(source);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("This version of Lithostitched is not supported", error);
        }
    }

    static SeededInjectors create(BiomeSource source, SeededBiomes base) {
        try {
            return new SeededInjectors(source, base);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("This version of Lithostitched is not supported", error);
        }
    }

    @Override
    public BiomeSource of(long seed, Formulas.Seeded formulas) {
        try {
            BiomeSource copy = (BiomeSource) this.original.getClass().getMethod("clone").invoke(this.original);
            this.functions.forEach(formulas::teach);
            this.delegate.set(copy, this.base.of(seed, formulas));
            this.randomState.set(copy, formulas.randomState());
            return copy;
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("This version of Lithostitched is not supported", error);
        }
    }
}
