package io.github.clonnix.terrasketch.worldgen;

import com.google.gson.JsonObject;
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
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * The formulas that a generator makes its terrain with, for any seed. Since 26.3, the game keeps formulas without any
 * seed, and compiles them for one when they are needed.
 */
final class Formulas {
    private final ChunkGenerator generator;
    private final LevelHeightAccessor bounds;
    private final RegistryAccess registries;
    private final HolderGetter<NormalNoise> noises;
    /** Null for generators without any formulas. */
    private final NoiseGeneratorSettings settings;
    private final NoiseRouter router;
    private final Cells cells;
    /** Without cells, which is faster for places that are far apart. */
    private final DensityFunction roughDensity;
    private final DensityFunction roughDepth;

    Formulas(ChunkGenerator generator, LevelHeightAccessor bounds, RegistryAccess registries) {
        this.generator = generator;
        this.bounds = bounds;
        this.registries = registries;
        this.noises = registries.lookupOrThrow(Registries.NOISE);
        this.settings = generator instanceof NoiseBasedChunkGenerator noise ? noise.generatorSettings().value() : null;
        this.router = this.settings == null ? null : this.settings.noiseRouter();
        Cells[] found = new Cells[1];

        if (this.settings == null) {
            this.roughDensity = null;
            this.roughDepth = null;
        } else {
            this.roughDensity = replace(this.router.finalDensity(), function -> {
                Cells cells = Cells.of(function);
                found[0] = cells == null ? found[0] : cells;
                return cells == null ? null : cells.input();
            });
            this.roughDepth = replace(this.router.depth(), function -> Cells.of(function) == null ? null : Cells.of(function).input());
        }

        this.cells = found[0] == null ? new Cells(null, 4, 8) : found[0];
    }

    /** Generators always read the formulas in their settings, which mods change before this terrain is made. */
    void follow(ServerLevel level) {
    }

    /** Changes parts of a formula. A replacement is looked through again. */
    private static DensityFunction replace(DensityFunction function, UnaryOperator<DensityFunction> change) {
        // The same parts often return at many places.
        Map<DensityFunction, DensityFunction> known = new IdentityHashMap<>();
        return new DfRewriteRule() {
            @Override
            public DensityFunction rewrite(DensityFunction part) {
                DensityFunction done = known.get(part);

                if (done == null) {
                    DensityFunction changed = change.apply(part);
                    done = changed == null ? part.rewriteChildren(this) : this.rewrite(changed);
                    known.put(part, done);
                }

                return done;
            }
        }.rewrite(function);
    }

    /** Whether the generator uses formulas at all. */
    boolean exist() {
        return this.settings != null;
    }

    /** Whether seeds of this terrain can be searched. Superflat worlds, for example, look the same for every seed. */
    boolean canBeSearched() {
        return this.exist() && !this.settings.useLegacyRandomSource();
    }

    int minY() {
        return this.settings.noiseSettings().minY();
    }

    int maxY() {
        return this.settings.noiseSettings().minY() + this.settings.noiseSettings().height();
    }

    int seaLevel() {
        return this.generator.getSeaLevel();
    }

    int cellWidth() {
        return this.cells.width();
    }

    int cellHeight() {
        return this.cells.height();
    }

    /** What the game itself would use for a seed. */
    RandomState open(long seed) {
        RandomState state = Versions.open(this.noises, seed, this.generator, this.bounds);

        if (Lithostitched.isInstalled() && this.exist()) {
            Stream.of(this.router.temperature(), this.router.vegetation(), this.router.continents(), this.router.erosion(), this.router.depth(),
                    this.router.ridges(), this.router.chunkSurfaceLevel()).forEach(function -> {
                DensityFunction changed = Tectonic.withGameNoises(function);

                if (changed != function) {
                    Versions.teach(state, function, changed);
                }
            });
        }

        return state;
    }

    private static SamplerContext remembering() {
        return SamplerContext.builder().enableCaches().build();
    }

    /** Exactly the terrain of the game. For one thread, because it remembers places. */
    PointFormula density(RandomState state, long seed, Terrain terrain) {
        DensityFunction smooth = new DfRewriteRule() {
            private final Map<DensityFunction, DensityFunction> known = new IdentityHashMap<>();

            @Override
            public DensityFunction rewrite(DensityFunction part) {
                DensityFunction done = this.known.get(part);

                if (done == null) {
                    Cells cells = Cells.of(part);
                    done = cells != null
                            ? new RememberedFormulas.Smooth(this.rewrite(cells.input()), cells.width(), cells.height(), terrain.minY(), terrain.maxY())
                            : RememberedFormulas.isColumn(part)
                            ? new RememberedFormulas.Column(this.rewrite(RememberedFormulas.withoutCache(part)))
                            : part.rewriteChildren(this);
                    this.known.put(part, done);
                }

                return done;
            }
        }.rewrite(Tectonic.withGameNoises(this.router.finalDensity()));

        DensitySampler sampler = Versions.compile(state, smooth);
        SamplerContext context = remembering();
        return (x, y, z) -> sampler.sampleValue(context, x, y, z);
    }

    /** For one thread, because it remembers places. */
    Climate.Sampler climate(RandomState state, long seed) {
        return state.createClimateSampler(remembering());
    }

    static Holder<Biome> biome(BiomeSource source, int x, int y, int z, Climate.Sampler climate) {
        return source.createResolver(climate).getNoiseBiome(x >> 2, y >> 2, z >> 2);
    }

    /** What a structure wants to know before it says whether it starts in a chunk. */
    static Structure.GenerationContext context(RegistryAccess registries, ChunkGenerator generator, BiomeSource biomes, RandomState state,
                                               StructureTemplateManager templates, long seed, ChunkPos chunk, LevelHeightAccessor bounds, Structure structure) {
        return new Structure.GenerationContext(registries, generator, biomes, state.createClimateSampler(remembering()), state, templates, seed, chunk, bounds,
                structure.biomes()::contains);
    }

    /** Written down for the native search. */
    JsonObject export() {
        return FormulaExport.export(this.router, this.registries);
    }

    Seeded of(long seed) {
        return new Seeded(seed);
    }

    /** The formulas for a single seed, prepared when they are needed. Used by one thread, and only rough between the corners of cells. */
    final class Seeded {
        private final long seed;
        private final SamplerContext context = remembering();
        private RandomState state;
        private DensitySampler density;
        private DensitySampler depth;

        private Seeded(long seed) {
            this.seed = seed;
        }

        /** What the game itself would use for this seed. */
        RandomState randomState() {
            if (this.state == null) {
                this.state = Formulas.this.open(this.seed);

                if (Lithostitched.isInstalled()) {
                    NoiseRouter router = Formulas.this.router;
                    Stream.of(router.temperature(), router.vegetation(), router.continents(), router.erosion(), router.depth(), router.ridges(),
                            router.chunkSurfaceLevel(), router.finalDensity(), Formulas.this.roughDensity, Formulas.this.roughDepth).forEach(this::teach);
                }
            }

            return this.state;
        }

        /** Some formulas of Lithostitched belong to the seed of the world that runs. This makes the game use others for them. */
        void teach(DensityFunction function) {
            DensityFunction seeded = Lithostitched.withSeed(function, this.seed);

            if (seeded != function) {
                Versions.teach(this.randomState(), function, seeded);
            }
        }

        double depth(int x, int z) {
            if (this.depth == null) {
                this.depth = this.randomState().getSampler(Formulas.this.roughDepth);
            }

            return this.depth.sampleValue(this.context, x, Formulas.this.seaLevel(), z);
        }

        double density(int x, int y, int z) {
            if (this.density == null) {
                this.density = this.randomState().getSampler(Formulas.this.roughDensity);
            }

            return this.density.sampleValue(this.context, x, y, z);
        }

        /** The numbers that decide which biome is where, except for the depth. */
        List<Double> climate(int x, int z) {
            Climate.Sampler climate = this.climate();
            return Stream.of(climate.temperature(), climate.humidity(), climate.continentalness(), climate.erosion(), climate.weirdness())
                    .map(part -> (double) part.sampleValue(x, Formulas.this.seaLevel(), z)).toList();
        }

        Climate.Sampler climate() {
            return this.randomState().createClimateSampler(this.context);
        }

        /** The same, but calculated outside of the game. */
        Climate.Sampler climate(FastGenerator.World world) {
            FastClimate values = new FastClimate(world, this.seed);
            Climate.Sampler climate = new Climate.Sampler(values.value(0), values.value(1), values.value(2), values.value(3), values.value(4), values.value(5));
            PlatformHooks.INSTANCE.setSeed(climate, this.seed);
            return climate;
        }

        /** Null, because structures ask for biomes in the same way as chunks do. */
        Climate.Sampler structureClimate() {
            return null;
        }
    }
}
