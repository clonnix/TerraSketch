package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.TerraSketch;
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
import net.minecraft.world.level.levelgen.RandomState;

/**
 * The terrain of whatever generator the player selected, vanilla or modded. Asks the generator's own formulas, so
 * there is nothing in here about specific mods.
 */
public final class GeneratorTerrain implements Terrain {
    private static final int SAMPLES = 256;

    private final ChunkGenerator generator;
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

    private GeneratorTerrain(ChunkGenerator generator, DimensionType type, RegistryAccess registries, long seed, RandomState random) {
        this.generator = generator;
        this.bounds = LevelHeightAccessor.create(type.minY(), type.height());
        this.noiseBased = generator instanceof NoiseBasedChunkGenerator;

        this.seed = seed;
        this.settings = generator instanceof NoiseBasedChunkGenerator noise
                ? noise.generatorSettings().value()
                : NoiseGeneratorSettings.dummy();
        this.random = random != null ? random
                : RandomState.create(this.settings, registries.lookupOrThrow(Registries.NOISE), seed);

        if (this.noiseBased) {
            this.minY = Math.max(type.minY(), this.settings.noiseSettings().minY());
            this.maxY = Math.min(type.minY() + type.height(), this.settings.noiseSettings().minY() + this.settings.noiseSettings().height());
            this.cellWidth = this.settings.noiseSettings().getCellWidth();
            this.cellHeight = this.settings.noiseSettings().getCellHeight();
        } else {
            this.minY = type.minY();
            this.maxY = type.minY() + type.height();
            this.cellWidth = 4;
            this.cellHeight = 8;
        }
    }

    /** Opens a dimension the way it would be generated with the current choices on the create world screen. */
    public static GeneratorTerrain open(WorldCreationContext context, ResourceKey<LevelStem> dimension, long seed) {
        LevelStem stem = context.selectedDimensions().bake(context.datapackDimensions()).dimensions().getOrThrow(dimension);
        return new GeneratorTerrain(stem.generator(), stem.type().value(), context.worldgenLoadContext(), seed, null);
    }

    /** Reads the generator of a running world. */
    public static GeneratorTerrain of(ServerLevel level) {
        return new GeneratorTerrain(level.getChunkSource().getGenerator(), level.dimensionType(), level.registryAccess(),
                level.getSeed(), level.getChunkSource().randomState());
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

        return PointReading.prepare(NoiseWiring.finalDensity(this.settings, this.random, this.seed), this);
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
