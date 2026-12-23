package io.github.clonnix.terrasketch.worldgen;

import com.google.gson.JsonObject;
import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import io.github.clonnix.terrasketch.core.terrain.Terrain;
import io.github.clonnix.terrasketch.platform.PlatformHooks;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.List;
import java.util.stream.Stream;

/** The formulas that a generator makes its terrain with, for any seed. How the game keeps those differs a lot between versions. */
final class Formulas {
    private final NoiseGeneratorSettings settings;
    private final RegistryAccess registries;
    private final HolderGetter<NormalNoise.NoiseParameters> noises;
    private final boolean noiseBased;
    private NoiseRouter router;
    private boolean running;
    private volatile boolean compiled;

    Formulas(ChunkGenerator generator, LevelHeightAccessor bounds, RegistryAccess registries) {
        this.noiseBased = generator instanceof NoiseBasedChunkGenerator;
        this.settings = generator instanceof NoiseBasedChunkGenerator noise ? noise.generatorSettings().value() : NoiseGeneratorSettings.dummy();
        this.registries = registries;
        this.noises = registries.lookupOrThrow(Registries.NOISE);
        this.router = this.settings.noiseRouter();
    }

    /** Uses the ones of a running world, including everything that other mods changed while it started. */
    void follow(ServerLevel level) {
        NoiseRouter found = OriginalFormulas.of(level.getChunkSource().randomState().router());

        if (found == null) {
            TerraSketch.LOGGER.warn("The formulas of the running world cannot be read, using the ones from before it started");
        } else {
            this.router = found;
            this.running = true;
        }
    }

    /** Whether the generator uses formulas at all. */
    boolean exist() {
        return this.noiseBased;
    }

    /** Whether seeds of this terrain can be searched. Superflat worlds, for example, look the same for every seed. */
    boolean canBeSearched() {
        return this.noiseBased && !this.settings.useLegacyRandomSource();
    }

    int minY() {
        return this.settings.noiseSettings().minY();
    }

    int maxY() {
        return this.settings.noiseSettings().minY() + this.settings.noiseSettings().height();
    }

    int seaLevel() {
        return this.settings.seaLevel();
    }

    int cellWidth() {
        return this.settings.noiseSettings().getCellWidth();
    }

    int cellHeight() {
        return this.settings.noiseSettings().getCellHeight();
    }

    /** What the game itself would use for a seed. */
    RandomState open(long seed) {
        return RandomState.create(this.settings, this.noises, seed);
    }

    private NoiseRouter wire(long seed) {
        return NoiseWiring.router(this.router, this.settings, this.noises, seed);
    }

    /** Exactly the terrain of the game. For one thread, because it remembers places. */
    PointFormula density(RandomState state, long seed, Terrain terrain) {
        DensityFunction density = this.finalDensity(state, seed, terrain);
        return (x, y, z) -> density.compute(new DensityFunction.SinglePointContext(x, y, z));
    }

    private DensityFunction finalDensity(RandomState state, long seed, Terrain terrain) {
        if (!this.compiled && !this.running) {
            try {
                return PointReading.prepare(state.router().finalDensity(), terrain);
            } catch (RuntimeException error) {
                TerraSketch.LOGGER.info("Another mod compiled the terrain formulas, reading the original ones instead");
                TerraSketch.LOGGER.debug("The compiled formulas failed with", error);
                this.compiled = true;
            }
        }

        return PointReading.prepare(this.wire(seed).finalDensity(), terrain);
    }

    /** For one thread, because it remembers places. */
    Climate.Sampler climate(RandomState state, long seed) {
        return this.canBeSearched() ? PointReading.climate(this.wire(seed), this.settings) : state.sampler();
    }

    static Holder<Biome> biome(BiomeSource source, int x, int y, int z, Climate.Sampler climate) {
        return source.getNoiseBiome(x >> 2, y >> 2, z >> 2, climate);
    }

    /** What a structure wants to know before it says whether it starts in a chunk. */
    static Structure.GenerationContext context(RegistryAccess registries, ChunkGenerator generator, BiomeSource biomes, RandomState state,
                                               StructureTemplateManager templates, long seed, ChunkPos chunk, LevelHeightAccessor bounds, Structure structure) {
        return new Structure.GenerationContext(registries, generator, biomes, state, templates, seed, chunk, bounds, structure.biomes()::contains);
    }

    /** Written down for the native search. */
    JsonObject export() {
        return FormulaExport.export(this.router, this.settings, this.registries);
    }

    Seeded of(long seed) {
        return new Seeded(seed);
    }

    /** The formulas for a single seed, prepared when they are needed. Used by one thread, and only rough between the corners of cells. */
    final class Seeded {
        private final long seed;
        private final NoiseWiring wiring;
        private DensityFunction density;
        private DensityFunction depth;

        private Seeded(long seed) {
            this.seed = seed;
            this.wiring = new NoiseWiring(Formulas.this.settings, Formulas.this.noises, seed);
        }

        /** Can be read at any place, and does not remember any. */
        DensityFunction wire(DensityFunction function) {
            return PointReading.withoutMarks(this.wiring.wire(function));
        }

        private DensityFunction prepare(DensityFunction function) {
            return PointReading.prepareRough(this.wiring.wire(function));
        }

        double depth(int x, int z) {
            if (this.depth == null) {
                this.depth = this.prepare(Formulas.this.router.depth());
            }

            return this.depth.compute(new DensityFunction.SinglePointContext(x, Formulas.this.seaLevel(), z));
        }

        double density(int x, int y, int z) {
            if (this.density == null) {
                this.density = this.prepare(Formulas.this.router.finalDensity());
            }

            return this.density.compute(new DensityFunction.SinglePointContext(x, y, z));
        }

        /** The numbers that decide which biome is where, except for the depth. */
        List<Double> climate(int x, int z) {
            NoiseRouter router = this.wiring.wire(Formulas.this.router);
            DensityFunction.SinglePointContext place = new DensityFunction.SinglePointContext(x, Formulas.this.seaLevel(), z);
            return Stream.of(router.temperature(), router.vegetation(), router.continents(), router.erosion(), router.ridges())
                    .map(function -> PointReading.prepareRough(function).compute(place)).toList();
        }

        Climate.Sampler climate() {
            return PointReading.climate(this.wiring.wire(Formulas.this.router), Formulas.this.settings);
        }

        /** The same, but calculated outside of the game. */
        Climate.Sampler climate(FastGenerator.World world) {
            FastClimate values = new FastClimate(world, this.seed);
            return new Climate.Sampler(values.new Value(0), values.new Value(1), values.new Value(2), values.new Value(3), values.new Value(4), values.new Value(5),
                    Formulas.this.settings.spawnTarget());
        }

        /**
         * Structures ask for biomes at their real height. Chunks do not: everything that is the same for a whole column is
         * read at height 0 there. Some mods have formulas where that makes a difference.
         *
         * @return null when there is no difference
         */
        Climate.Sampler structureClimate() {
            if (!Lithostitched.isInstalled()) {
                return null;
            }

            NoiseRouter router = this.wiring.wire(Formulas.this.router);
            return new Climate.Sampler(PointReading.withoutMarks(router.temperature()), PointReading.withoutMarks(router.vegetation()),
                    PointReading.withoutMarks(router.continents()), PointReading.withoutMarks(router.erosion()), PointReading.withoutMarks(router.depth()),
                    PointReading.withoutMarks(router.ridges()), Formulas.this.settings.spawnTarget());
        }

        /** What the game itself would use for this seed. */
        RandomState randomState() {
            RandomState state = Formulas.this.open(this.seed);

            if (Lithostitched.isInstalled()) {
                // Some of its formulas still belong to the seed of the world that runs.
                state.router = this.wiring.wire(Formulas.this.router);
                state.sampler = this.structureClimate();
                PlatformHooks.INSTANCE.setSeed(state.sampler, this.seed);
            }

            return state;
        }
    }
}
