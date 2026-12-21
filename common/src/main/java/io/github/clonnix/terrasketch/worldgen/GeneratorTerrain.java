package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.SketchField;
import io.github.clonnix.terrasketch.core.terrain.HeightSampler;
import io.github.clonnix.terrasketch.core.terrain.Terrain;
import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.IntStream;

/**
 * The terrain of whatever generator the player selected, vanilla or modded. Asks the generator's own formulas, so
 * there is nothing in here about specific mods.
 */
public final class GeneratorTerrain implements Terrain {
    private static final int SAMPLES = 256;

    private final ChunkGenerator generator;
    private final RegistryAccess registries;
    private final RandomState random;
    private final LevelHeightAccessor bounds;
    private final NoiseGeneratorSettings settings;
    private final long seed;
    private final boolean noiseBased;
    private final int minY;
    private final int maxY;
    private final int cellWidth;
    private final int cellHeight;
    private volatile boolean compiled;

    private GeneratorTerrain(ChunkGenerator generator, LevelHeightAccessor bounds, RegistryAccess registries, long seed) {
        this.generator = generator;
        this.registries = registries;
        this.bounds = bounds;
        this.noiseBased = generator instanceof NoiseBasedChunkGenerator;

        this.seed = seed;
        this.settings = generator instanceof NoiseBasedChunkGenerator noise
                ? noise.generatorSettings().value()
                : NoiseGeneratorSettings.dummy();
        this.random = RandomState.create(this.settings, registries.lookupOrThrow(Registries.NOISE), seed);

        if (this.noiseBased) {
            this.minY = Math.max(bounds.getMinBuildHeight(), this.settings.noiseSettings().minY());
            this.maxY = Math.min(bounds.getMaxBuildHeight(), this.settings.noiseSettings().minY() + this.settings.noiseSettings().height());
            this.cellWidth = this.settings.noiseSettings().getCellWidth();
            this.cellHeight = this.settings.noiseSettings().getCellHeight();
        } else {
            this.minY = bounds.getMinBuildHeight();
            this.maxY = bounds.getMaxBuildHeight();
            this.cellWidth = 4;
            this.cellHeight = 8;
        }
    }

    /** Opens a dimension the way it would be generated with the current choices on the create world screen. */
    public static GeneratorTerrain open(WorldCreationContext context, ResourceKey<LevelStem> dimension, long seed) {
        LevelStem stem = context.selectedDimensions().bake(context.datapackDimensions()).dimensions().getOrThrow(dimension);
        return new GeneratorTerrain(stem.generator(), boundsOf(stem.type().value()), context.worldgenLoadContext(), seed);
    }

    /** The natural terrain of a running world, even if that world has a drawing in it. */
    public static GeneratorTerrain of(ServerLevel level) {
        return new GeneratorTerrain(level.getChunkSource().getGenerator(), boundsOf(level.dimensionType()), level.registryAccess(),
                level.getSeed());
    }

    private static LevelHeightAccessor boundsOf(DimensionType type) {
        return LevelHeightAccessor.create(type.minY(), type.height());
    }

    /** Whether drawings can change this terrain. Superflat worlds, for example, have no formulas to change. */
    public boolean canBeSketched() {
        return this.noiseBased && !this.settings.useLegacyRandomSource();
    }

    /** The same terrain with a drawing in it. */
    public GeneratorTerrain withSketch(Sketch sketch) {
        if (sketch.isEmpty() || !this.canBeSketched()) {
            return this;
        }

        GeneratorTerrain bent = new GeneratorTerrain(this.generator, this.bounds, this.registries, this.seed);
        this.bend(bent.random, sketch);
        return bent;
    }

    /** Puts a drawing into a world. Has to happen before any chunk of it is made. */
    public static void bend(ServerLevel level, Sketch sketch) {
        GeneratorTerrain natural = of(level);

        if (!sketch.isEmpty() && natural.canBeSketched()) {
            natural.bend(level.getChunkSource().randomState(), sketch);
        }
    }

    /** How a drawing changes this terrain. */
    public SketchField fieldOf(Sketch sketch) {
        return new SketchField(sketch, this.seed, this.seaLevel(), this.maxY - 16, this.heights());
    }

    private void bend(RandomState target, Sketch sketch) {
        SketchField field = this.fieldOf(sketch);
        TerrainBending.apply(target, this.originalRouter(), this.settings, this.generator.getBiomeSource(), field);
    }

    private SketchField.Heights heights() {
        Queue<TerrainSampler> samplers = new ConcurrentLinkedQueue<>();

        return new SketchField.Heights() {
            @Override
            public int at(int x, int z) {
                TerrainSampler sampler = this.take();
                int height = new HeightSampler(GeneratorTerrain.this, sampler).approximate(x, z, GeneratorTerrain.this.cellHeight);
                samplers.add(sampler);
                return height;
            }

            @Override
            public boolean isSolid(int x, int y, int z) {
                TerrainSampler sampler = this.take();
                boolean solid = sampler.density(x, y, z) > 0.0;
                samplers.add(sampler);
                return solid;
            }

            /** Samplers belong to one thread at a time, so threads borrow them. */
            private TerrainSampler take() {
                TerrainSampler sampler = samplers.poll();
                return sampler == null ? GeneratorTerrain.this.openSampler() : sampler;
            }
        };
    }

    private NoiseRouter originalRouter() {
        return NoiseWiring.router(this.settings, this.registries.lookupOrThrow(Registries.NOISE), this.seed);
    }

    /** Opens other seeds of the same generator, only as precisely as needed to compare them with a drawing. */
    public SeedSearch.Worlds searchWorlds(boolean withBiomes) {
        return seed -> {
            NoiseRouter router = NoiseWiring.router(this.settings, this.registries.lookupOrThrow(Registries.NOISE), seed);
            return new SearchTerrain(router, TerrainBending.sampler(router, this.settings),
                    withBiomes ? this.generator.getBiomeSource() : null, this.minY, this.maxY);
        };
    }

    /** About how high the land is, for drawings to start with heights that fit. */
    public int typicalLandHeight() {
        SeedSearch.World world = this.searchWorlds(false).open(this.seed);
        int[] land = IntStream.range(0, 100).map(i -> world.height((i % 10 - 5) * 700, (i / 10 - 5) * 700))
                .filter(height -> height >= this.seaLevel()).sorted().toArray();
        return land.length == 0 ? this.seaLevel() + 12 : land[land.length / 2];
    }

    /** The ids of all biomes that this generator can make. */
    public List<String> biomes() {
        return this.generator.getBiomeSource().possibleBiomes().stream()
                .flatMap(biome -> biome.unwrapKey().stream()).map(key -> key.location().toString()).sorted().toList();
    }

    /** The highest place that a drawing can reach. */
    public int maxHeight() {
        return this.maxY - 16;
    }

    /**
     * Whether another terrain looks the same as far as a number of samples can tell. Mods can add biomes or change the
     * generator while a world starts, and then the first impression of the terrain is not right.
     */
    public boolean looksLike(GeneratorTerrain other) {
        TerrainSampler mine = this.openSampler();
        TerrainSampler theirs = other.openSampler();

        for (int i = 0; i < SAMPLES; i++) {
            int x = (i % 16 - 8) * 1021;
            int z = (i / 16 - 8) * 977;
            int y = this.seaLevel() + 8;

            if (!this.biome(x, y, z).unwrapKey().equals(other.biome(x, y, z).unwrapKey())) {
                return false;
            }

            if (mine.hasDensity() != theirs.hasDensity()
                    || mine.hasDensity() && Math.abs(mine.density(x, y, z) - theirs.density(x, y, z)) > 1.0e-6) {
                return false;
            }
        }

        return true;
    }

    private Holder<Biome> biome(int x, int y, int z) {
        return this.generator.getBiomeSource().getNoiseBiome(x >> 2, y >> 2, z >> 2, this.random.sampler());
    }

    @Override
    public int minY() {
        return this.minY;
    }

    @Override
    public int maxY() {
        return this.maxY;
    }

    @Override
    public int seaLevel() {
        return this.generator.getSeaLevel();
    }

    @Override
    public int cellWidth() {
        return this.cellWidth;
    }

    @Override
    public int cellHeight() {
        return this.cellHeight;
    }

    @Override
    public TerrainSampler openSampler() {
        return new Sampler(this.noiseBased ? this.finalDensity() : null);
    }

    private DensityFunction finalDensity() {
        if (!this.compiled) {
            try {
                return PointReading.prepare(this.random.router().finalDensity(), this);
            } catch (RuntimeException error) {
                TerraSketch.LOGGER.info("Another mod compiled the terrain formulas, reading the original ones instead");
                TerraSketch.LOGGER.debug("The compiled formulas failed with", error);
                this.compiled = true;
            }
        }

        return PointReading.prepare(this.originalRouter().finalDensity(), this);
    }

    private final class Sampler implements TerrainSampler {
        private final DensityFunction density;

        private Sampler(DensityFunction density) {
            this.density = density;
        }

        @Override
        public boolean hasDensity() {
            return this.density != null;
        }

        @Override
        public double density(int x, int y, int z) {
            return this.density.compute(new DensityFunction.SinglePointContext(x, y, z));
        }

        @Override
        public int surfaceHeight(int x, int z) {
            GeneratorTerrain terrain = GeneratorTerrain.this;
            return terrain.generator.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, terrain.bounds, terrain.random) - 1;
        }

        @Override
        public long surface(int x, int y, int z, boolean underwater) {
            return BiomeSurfaces.of(GeneratorTerrain.this.biome(x, y, z), new BlockPos(x, y, z), underwater);
        }
    }
}
