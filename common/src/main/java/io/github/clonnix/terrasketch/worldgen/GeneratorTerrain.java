package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.core.terrain.Terrain;
import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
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
    private final ChunkGenerator generator;
    private final RandomState random;
    private final LevelHeightAccessor bounds;
    private final boolean noiseBased;
    private final int minY;
    private final int maxY;
    private final int cellWidth;
    private final int cellHeight;

    private GeneratorTerrain(ChunkGenerator generator, DimensionType type, RegistryAccess registries, long seed) {
        this.generator = generator;
        this.bounds = LevelHeightAccessor.create(type.minY(), type.height());
        this.noiseBased = generator instanceof NoiseBasedChunkGenerator;

        NoiseGeneratorSettings settings = generator instanceof NoiseBasedChunkGenerator noise
                ? noise.generatorSettings().value()
                : NoiseGeneratorSettings.dummy();
        this.random = RandomState.create(settings, registries.lookupOrThrow(Registries.NOISE), seed);

        if (this.noiseBased) {
            this.minY = Math.max(type.minY(), settings.noiseSettings().minY());
            this.maxY = Math.min(type.minY() + type.height(), settings.noiseSettings().minY() + settings.noiseSettings().height());
            this.cellWidth = settings.noiseSettings().getCellWidth();
            this.cellHeight = settings.noiseSettings().getCellHeight();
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
        return new GeneratorTerrain(stem.generator(), stem.type().value(), context.worldgenLoadContext(), seed);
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
        return new Sampler(this.noiseBased ? PointReading.prepare(this.random.router().finalDensity(), this) : null);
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
        public int surfaceColor(int x, int y, int z, boolean underwater) {
            GeneratorTerrain terrain = GeneratorTerrain.this;
            Holder<Biome> biome = terrain.generator.getBiomeSource()
                    .getNoiseBiome(x >> 2, y >> 2, z >> 2, terrain.random.sampler());
            return BiomeColors.ground(biome, new BlockPos(x, y, z), underwater);
        }
    }
}
