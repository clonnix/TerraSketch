package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.Arrays;
import java.util.Comparator;

/** Opens other seeds of the same generator, and only calculates what is asked for. */
final class SearchWorlds implements SeedSearch.Worlds {
    private static final int STEP = 16;
    private static final long[] EXAMPLES = {11L, 222L, 3333L, 44444L};
    private static final int SAMPLES_PER_EXAMPLE = 256;
    private static final int GROUPS = 64;
    /** The estimate has to be this good, or the real heights are used. */
    private static final int LARGEST_ERROR = 20;

    private final NoiseGeneratorSettings settings;
    private final HolderGetter<NormalNoise.NoiseParameters> noises;
    private final SeededBiomes biomes;
    private final StructurePlaces structures;
    private final int minY;
    private final int maxY;
    private double[] groupStarts;
    private int[] groupHeights;

    SearchWorlds(NoiseGeneratorSettings settings, HolderGetter<NormalNoise.NoiseParameters> noises, SeededBiomes biomes,
                 StructurePlaces structures, int minY, int maxY) {
        this.settings = settings;
        this.noises = noises;
        this.biomes = biomes;
        this.structures = structures;
        this.minY = minY;
        this.maxY = maxY;
        this.learnHeights();
    }

    /**
     * Generators first decide roughly how high the ground is, with a formula that only looks at a column once. What that
     * number means differs between generators, so this learns it from places where the real height is known as well.
     */
    private void learnHeights() {
        double[][] samples = new double[EXAMPLES.length * SAMPLES_PER_EXAMPLE][];

        for (int i = 0; i < samples.length; i++) {
            if (i % SAMPLES_PER_EXAMPLE == 0) {
                World world = this.open(EXAMPLES[i / SAMPLES_PER_EXAMPLE]);

                for (int j = 0; j < SAMPLES_PER_EXAMPLE; j++) {
                    int x = (j % 16 - 8) * 1019;
                    int z = (j / 16 - 8) * 1033;
                    samples[i + j] = new double[]{world.depth(x, z), world.height(x, z)};
                }
            }
        }

        Arrays.sort(samples, Comparator.comparingDouble(sample -> sample[0]));
        int size = samples.length / GROUPS;
        double[] starts = new double[GROUPS];
        int[] heights = new int[GROUPS];
        double[] errors = new double[samples.length];

        for (int group = 0; group < GROUPS; group++) {
            double[][] members = Arrays.copyOfRange(samples, group * size, (group + 1) * size);
            starts[group] = members[0][0];
            heights[group] = (int) Arrays.stream(members).mapToDouble(member -> member[1]).sorted().toArray()[size / 2];

            for (int i = 0; i < size; i++) {
                errors[group * size + i] = Math.abs(members[i][1] - heights[group]);
            }
        }

        Arrays.sort(errors);
        double error = errors[errors.length * 3 / 4];

        if (error <= LARGEST_ERROR) {
            this.groupStarts = starts;
            this.groupHeights = heights;
        }

        TerraSketch.LOGGER.info("Heights can be estimated within {} blocks for most places, so the search {} estimates",
                (int) error, error <= LARGEST_ERROR ? "uses" : "does not use");
    }

    @Override
    public World open(long seed) {
        return new World(seed);
    }

    final class World implements SeedSearch.World {
        private final long seed;
        private final NoiseWiring wiring;
        private DensityFunction density;
        private DensityFunction depth;
        private Climate.Sampler climate;
        private BiomeSource biomeSource;
        private StructurePlaces.OfSeed places;

        private World(long seed) {
            this.seed = seed;
            this.wiring = new NoiseWiring(SearchWorlds.this.settings, SearchWorlds.this.noises, seed);
        }

        private DensityFunction prepare(DensityFunction function) {
            return PointReading.prepareRough(function.mapAll(this.wiring));
        }

        private double depth(int x, int z) {
            if (this.depth == null) {
                this.depth = this.prepare(SearchWorlds.this.settings.noiseRouter().depth());
            }

            return this.depth.compute(new DensityFunction.SinglePointContext(x, SearchWorlds.this.settings.seaLevel(), z));
        }

        @Override
        public int roughHeight(int x, int z) {
            if (SearchWorlds.this.groupStarts == null) {
                return this.height(x, z);
            }

            int found = Arrays.binarySearch(SearchWorlds.this.groupStarts, this.depth(x, z));
            return SearchWorlds.this.groupHeights[Math.max(0, found >= 0 ? found : -found - 2)];
        }

        @Override
        public int height(int x, int z) {
            for (int y = SearchWorlds.this.maxY - STEP; y > SearchWorlds.this.minY; y -= STEP) {
                if (this.isSolid(x, y, z)) {
                    int solid = y;
                    int air = y + STEP;

                    while (air - solid > 1) {
                        int middle = (air + solid) / 2;

                        if (this.isSolid(x, middle, z)) {
                            solid = middle;
                        } else {
                            air = middle;
                        }
                    }

                    return solid;
                }
            }

            return SearchWorlds.this.minY;
        }

        private boolean isSolid(int x, int y, int z) {
            if (this.density == null) {
                this.density = this.prepare(SearchWorlds.this.settings.noiseRouter().finalDensity());
            }

            return this.density.compute(new DensityFunction.SinglePointContext(x, y, z)) > 0.0;
        }

        private BiomeSource biomeSource() {
            if (this.biomeSource == null) {
                this.biomeSource = SearchWorlds.this.biomes.of(this.seed);
            }

            return this.biomeSource;
        }

        /** The numbers that biomes are chosen by. */
        Climate.Sampler climate() {
            if (this.climate == null) {
                NoiseRouter router = SearchWorlds.this.settings.noiseRouter();
                this.climate = new Climate.Sampler(this.prepare(router.temperature()), this.prepare(router.vegetation()),
                        this.prepare(router.continents()), this.prepare(router.erosion()), this.prepare(router.depth()),
                        this.prepare(router.ridges()), SearchWorlds.this.settings.spawnTarget());
            }

            return this.climate;
        }

        @Override
        public String biome(int x, int y, int z) {
            return this.biomeSource().getNoiseBiome(x >> 2, y >> 2, z >> 2, this.climate())
                    .unwrapKey().map(key -> key.location().toString()).orElse("");
        }

        @Override
        public double structureDistance(String id, int x, int z, double largest, boolean confirmed) {
            if (this.places == null) {
                this.places = SearchWorlds.this.structures.new OfSeed(this.seed, this.biomeSource(),
                        () -> RandomState.create(SearchWorlds.this.settings, SearchWorlds.this.noises, this.seed));
            }

            return this.places.distance(id, x, z, largest, confirmed);
        }
    }
}
