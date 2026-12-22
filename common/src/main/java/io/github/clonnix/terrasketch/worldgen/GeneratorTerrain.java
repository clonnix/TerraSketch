package io.github.clonnix.terrasketch.worldgen;

import com.google.gson.JsonObject;
import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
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
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.stream.IntStream;

/**
 * The terrain of whatever generator the player selected, vanilla or modded. Asks the generator's own formulas, so
 * there is nothing in here about specific mods.
 */
public final class GeneratorTerrain implements Terrain {
    private static final int SAMPLES = 256;
    /** For generators without formulas. Some of those have to make the whole land around a place to know anything about it. */
    private static final int FEW_SAMPLES = 16;

    private final ChunkGenerator generator;
    private final RegistryAccess registries;
    private final RandomState random;
    private StructureTemplateManager templates;
    /** From the running world, or null to use the one of the settings. */
    private NoiseRouter router;
    private StructurePlaces structures;
    private SearchWorlds searchWorlds;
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

    /** The terrain of a running world, including everything that other mods changed while it started. */
    public static GeneratorTerrain of(ServerLevel level) {
        GeneratorTerrain terrain = new GeneratorTerrain(level.getChunkSource().getGenerator(), boundsOf(level.dimensionType()),
                level.registryAccess(), level.getSeed());
        terrain.templates = level.getServer().getStructureManager();
        terrain.router = OriginalFormulas.of(level.getChunkSource().randomState().router());

        if (terrain.router == null) {
            TerraSketch.LOGGER.warn("The formulas of the running world cannot be read, using the ones from before it started");
        }

        return terrain;
    }

    private static LevelHeightAccessor boundsOf(DimensionType type) {
        return LevelHeightAccessor.create(type.minY(), type.height());
    }

    /** Whether seeds of this terrain can be searched. Superflat worlds, for example, look the same for every seed. */
    public boolean canBeSearched() {
        return this.noiseBased && !this.settings.useLegacyRandomSource();
    }

    private NoiseRouter originalRouter() {
        return NoiseWiring.router(this.router == null ? this.settings.noiseRouter() : this.router, this.settings, this.registries.lookupOrThrow(Registries.NOISE), this.seed);
    }

    /** Opens other seeds of the same generator. Takes a moment the first time. */
    public SeedSearch.Worlds searchWorlds() {
        return this.openedWorlds();
    }

    /** The same terrain outside of the game, which can also be given to the graphics card. Null if there is no such thing. */
    public FastGenerator fastGenerator() {
        return this.openedWorlds().fast();
    }

    private synchronized SearchWorlds openedWorlds() {
        if (this.searchWorlds == null) {
            this.searchWorlds = new SearchWorlds(this.router == null ? this.settings.noiseRouter() : this.router, this.settings, this.registries.lookupOrThrow(Registries.NOISE),
                    SeededBiomes.create(this.generator.getBiomeSource(), this.registries), this.structurePlaces(), this.minY, this.maxY, this::formulas);
        }

        return this.searchWorlds;
    }

    /** The formulas of this terrain, and with them some numbers that the game itself calculates, to compare with. */
    public JsonObject exportFormulas() {
        JsonObject json = this.formulas();
        json.add("examples", this.openedWorlds().examples());
        return json;
    }

    private JsonObject formulas() {
        JsonObject json = FormulaExport.export(this.router == null ? this.settings.noiseRouter() : this.router, this.settings, this.registries);
        json.addProperty("min_y", this.minY);
        json.addProperty("max_y", this.maxY);
        json.addProperty("sea_level", this.settings.seaLevel());
        return json;
    }

    private synchronized StructurePlaces structurePlaces() {
        if (this.structures == null) {
            this.structures = new StructurePlaces(this.generator, this.registries, this.bounds, this.templates);
        }

        return this.structures;
    }

    /** The ids of all structures that can be searched for. Empty until a world with this terrain runs. */
    public List<String> structures() {
        return this.structurePlaces().ids();
    }

    /** About how high the land is, for drawings to start with heights that fit. Can take very long, so not for the render thread. */
    public int typicalLandHeight() {
        HeightSampler sampler = new HeightSampler(this, this.openSampler());
        int[] land = IntStream.range(0, 100)
                .map(i -> sampler.approximate((i % 10 - 5) * 700, (i / 10 - 5) * 700, this.cellHeight * 2))
                .filter(height -> height >= this.seaLevel()).sorted().toArray();
        return land.length == 0 ? this.seaLevel() + 12 : land[land.length / 2];
    }

    /** The ids of all biomes that this generator can make. */
    public List<String> biomes() {
        return this.generator.getBiomeSource().possibleBiomes().stream()
                .flatMap(biome -> biome.unwrapKey().stream()).map(key -> key.location().toString()).sorted().toList();
    }

    /** The highest place that a drawing can ask for. */
    public int maxHeight() {
        return this.maxY - 16;
    }

    /**
     * Whether another terrain looks the same as far as a number of samples can tell. Mods can add biomes or change the
     * generator while a world starts, and then the first impression of the terrain is not right. Can take very long, so not
     * for the render thread.
     */
    public boolean looksLike(GeneratorTerrain other) {
        if (this.noiseBased != other.noiseBased) {
            return false;
        }

        TerrainSampler mine = this.openSampler();
        TerrainSampler theirs = other.openSampler();
        Climate.Sampler myClimate = this.openClimate();
        Climate.Sampler theirClimate = other.openClimate();

        for (int i = 0; i < SAMPLES; i += this.noiseBased ? 1 : SAMPLES / FEW_SAMPLES + 1) {
            int x = (i % 16 - 8) * 1021;
            int z = (i / 16 - 8) * 977;
            int y = this.seaLevel() + 8;

            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException();
            }

            if (!this.biome(myClimate, x, y, z).unwrapKey().equals(other.biome(theirClimate, x, y, z).unwrapKey())) {
                return false;
            }

            if (mine.hasDensity() != theirs.hasDensity()
                    || mine.hasDensity() && Math.abs(mine.density(x, y, z) - theirs.density(x, y, z)) > 1.0e-6) {
                return false;
            }
        }

        return true;
    }

    /** For one thread, because it remembers places. */
    private Climate.Sampler openClimate() {
        return this.canBeSearched() ? PointReading.climate(this.originalRouter(), this.settings) : this.random.sampler();
    }

    private Holder<Biome> biome(Climate.Sampler climate, int x, int y, int z) {
        return this.generator.getBiomeSource().getNoiseBiome(x >> 2, y >> 2, z >> 2, climate);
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
        if (!this.compiled && this.router == null) {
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
        private final Climate.Sampler climate = GeneratorTerrain.this.openClimate();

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

            // Some generators can only have one world open, so nobody may ask about one that is not shown any more.
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException();
            }

            return terrain.generator.getBaseHeight(x, z, Heightmap.Types.OCEAN_FLOOR_WG, terrain.bounds, terrain.random) - 1;
        }

        @Override
        public String biome(int x, int y, int z) {
            return GeneratorTerrain.this.biome(this.climate, x, y, z).unwrapKey().map(key -> key.location().toString()).orElse("");
        }

        @Override
        public long surface(int x, int y, int z, boolean underwater) {
            return BiomeSurfaces.of(GeneratorTerrain.this.biome(this.climate, x, y, z), new BlockPos(x, y, z), underwater);
        }
    }
}
