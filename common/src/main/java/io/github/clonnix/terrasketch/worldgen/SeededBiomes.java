package io.github.clonnix.terrasketch.worldgen;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.stream.Stream;

/**
 * Biomes of another seed than the one a generator was started with. Vanilla biomes only follow from the climate, but
 * the TerraBlender library also divides the world into regions for every mod, and those belong to a single seed.
 */
interface SeededBiomes {
    BiomeSource of(long seed, Formulas.Seeded formulas);

    static SeededBiomes create(BiomeSource source, RegistryAccess registries) {
        if (SeededInjectors.isNeeded(source)) {
            return SeededInjectors.create(source, create(SeededInjectors.unwrap(source), registries));
        }

        if (source instanceof MultiNoiseBiomeSource noise) {
            try {
                Object parameters = noise.parameters();
                Class<?> extended = Class.forName("terrablender.worldgen.IExtendedParameterList");

                if (extended.isInstance(parameters) && (boolean) extended.getMethod("isInitialized").invoke(parameters)) {
                    return new Regions(source, registries, parameters, extended);
                }
            } catch (ClassNotFoundException error) {
                // TerraBlender is not installed.
                return (seed, formulas) -> source;
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("This version of TerraBlender is not supported", error);
            }
        }

        return (seed, formulas) -> source;
    }

    final class Regions implements SeededBiomes {
        private final BiomeSource source;
        private final Climate.RTree<Holder<Biome>>[] trees;
        private final Object regionType;
        private final Object initialLayer;
        private final Method finalUniqueness;
        private final Method get;

        @SuppressWarnings("unchecked")
        private Regions(BiomeSource source, RegistryAccess registries, Object parameters, Class<?> extended) throws ReflectiveOperationException {
            this.source = source;
            this.trees = new Climate.RTree[(int) extended.getMethod("getTreeCount").invoke(parameters)];
            Method getTree = extended.getMethod("getTree", int.class);

            for (int i = 0; i < this.trees.length; i++) {
                try {
                    this.trees[i] = (Climate.RTree<Holder<Biome>>) getTree.invoke(parameters, i);
                } catch (InvocationTargetException error) {
                    // Regions without any biomes have no tree, and are never chosen either.
                    this.trees[i] = null;
                }
            }

            Class<?> type = Class.forName("terrablender.api.RegionType");
            Class<?> noise = Class.forName("terrablender.worldgen.noise.LayeredNoiseUtil");
            this.regionType = type.getField("OVERWORLD").get(null);
            this.initialLayer = noise.getMethod("initialUniqueness", RegistryAccess.class, type).invoke(null, registries, this.regionType);
            this.finalUniqueness = noise.getMethod("finalUniqueness", type, long.class, this.initialLayer.getClass());
            this.get = Class.forName("terrablender.worldgen.noise.Area").getMethod("get", int.class, int.class);
        }

        @Override
        public BiomeSource of(long seed, Formulas.Seeded formulas) {
            try {
                return new Source(this, this.finalUniqueness.invoke(null, this.regionType, seed, this.initialLayer));
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(error);
            }
        }

        private Holder<Biome> biome(Object area, int x, int y, int z, Climate.Sampler climate) {
            try {
                Climate.TargetPoint target = climate.sample(x, y, z);
                Holder<Biome> biome = this.trees[(int) this.get.invoke(area, x, z)].search(target, Climate.RTree.Node::distance);
                // Regions can leave a place to the normal biomes.
                boolean deferred = biome.unwrapKey().map(key -> key.location().toString().equals("terrablender:deferred_placeholder")).orElse(false);
                return deferred ? this.trees[0].search(target, Climate.RTree.Node::distance) : biome;
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(error);
            }
        }
    }

    /** Can be handed to the game wherever it wants to know the biomes of a world. */
    final class Source extends BiomeSource {
        private final Regions regions;
        private final Object area;

        private Source(Regions regions, Object area) {
            this.regions = regions;
            this.area = area;
        }

        @Override
        public Holder<Biome> getNoiseBiome(int x, int y, int z, Climate.Sampler climate) {
            return this.regions.biome(this.area, x, y, z, climate);
        }

        @Override
        protected Stream<Holder<Biome>> collectPossibleBiomes() {
            return this.regions.source.possibleBiomes().stream();
        }

        @Override
        protected MapCodec<? extends BiomeSource> codec() {
            throw new UnsupportedOperationException("Only exists while seeds are searched");
        }
    }
}
