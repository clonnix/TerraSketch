package io.github.clonnix.terrasketch.worldgen;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.clonnix.terrasketch.TerraSketch;
import io.github.clonnix.terrasketch.core.fast.FastGenerator;
import io.github.clonnix.terrasketch.core.sketch.RoughLayout;
import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Opens other seeds of the same generator, and only calculates what is asked for. */
final class SearchWorlds implements SeedSearch.Worlds {
    private static final int STEP = 16;
    /** How far above solid ground there can be a roof of a cave. */
    private static final int ROOF = 80;
    private static final int ROOF_STEP = 4;
    private static final long[] EXAMPLES = {11L, 222L, 3333L, 44444L};
    private static final int SAMPLES_PER_EXAMPLE = 256;
    private static final int GROUPS = 64;
    /** How many places the native generator is compared with. */
    private static final int COMPARED = 256;
    private static final int COMPARED_BIOMES = 32;
    /** The estimate has to be this good, or the real heights are used. */
    private static final int LARGEST_ERROR = 20;

    private final NoiseRouter router;
    private final NoiseGeneratorSettings settings;
    private final HolderGetter<NormalNoise.NoiseParameters> noises;
    private final SeededBiomes biomes;
    private final StructurePlaces structures;
    private final int minY;
    private final int maxY;
    /** Null when the formulas are too special for it. */
    private final FastGenerator fast;
    private final ThreadLocal<FastGenerator.World> fastWorlds;
    /** Whether the native generator also gets the right biomes. */
    private boolean hasFastClimate;
    private double[] groupStarts;
    private int[] groupHeights;

    SearchWorlds(NoiseRouter router, NoiseGeneratorSettings settings, HolderGetter<NormalNoise.NoiseParameters> noises, SeededBiomes biomes,
                 StructurePlaces structures, int minY, int maxY, Supplier<JsonObject> formulas) {
        this.router = router;
        this.settings = settings;
        this.noises = noises;
        this.biomes = biomes;
        this.structures = structures;
        this.minY = minY;
        this.maxY = maxY;
        this.fast = this.openFast(formulas);
        FastGenerator generator = this.fast;
        this.fastWorlds = generator == null ? null : ThreadLocal.withInitial(generator::openWorld);

        this.hasFastClimate = generator != null && generator.hasClimate() && this.checkClimate();

        if (this.fast == null || this.fast.estimateError() < 0) {
            this.learnHeights();
        }
    }

    /** Only uses the native generator when it gives the same ground as the game does. */
    private FastGenerator openFast(Supplier<JsonObject> formulas) {
        try {
            long start = System.nanoTime();
            FastGenerator opened = FastGenerator.open(formulas.get().toString());
            FastGenerator.World world = opened.openWorld();
            int wrong = 0;

            for (int i = 0; i < COMPARED; i++) {
                long seed = EXAMPLES[i % EXAMPLES.length];
                int x = (i % 16 - 8) * 1531;
                int z = (i / 16 - 8) * 1789;
                wrong += Math.abs(world.height(seed, x, z) - this.open(seed).height(x, z)) > 2 ? 1 : 0;
            }

            if (wrong > COMPARED / 50) {
                TerraSketch.LOGGER.warn("The native search is wrong about {} of {} places, so it is not used", wrong, COMPARED);
                return null;
            }

            TerraSketch.LOGGER.info("The native search is ready after {} ms, {} of {} places are different, estimates are {} blocks off, caves {}",
                    (System.nanoTime() - start) / 1_000_000L, wrong, COMPARED, opened.estimateError(), opened.hasSurface() ? "only matter for the last check" : "cost nothing extra");
            return opened;
        } catch (RuntimeException error) {
            TerraSketch.LOGGER.info("The native search cannot be used: {}", error.getMessage());
            TerraSketch.LOGGER.debug("The reason", error);
            return null;
        }
    }

    /** Whether biomes are the same with the climate of the native generator. A few places are right on a border. */
    private boolean checkClimate() {
        int wrong = 0;

        for (long seed : EXAMPLES) {
            World world = this.open(seed);

            for (int i = 0; i < COMPARED_BIOMES; i++) {
                int x = (i % 8 - 4) * 2017;
                int z = (i / 8 - 4) * 1213;
                int y = world.height(x, z);
                wrong += world.biome(x, y, z, world.slowClimate()).equals(world.biome(x, y, z, world.fastClimate())) ? 0 : 1;
            }
        }

        TerraSketch.LOGGER.info("The native search has {} of {} biomes wrong", wrong, EXAMPLES.length * COMPARED_BIOMES);
        return wrong <= EXAMPLES.length * COMPARED_BIOMES / 50;
    }

    FastGenerator fast() {
        return this.fast;
    }

    @Override
    public SeedSearch.Scout openScout(RoughLayout layout) {
        return this.fast == null ? null : this.fast.openScout(layout);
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

    /** Numbers of a few places in a few worlds: seed, x, z, depth, five for the climate, height, and pairs of y and density. */
    JsonArray examples() {
        JsonArray all = new JsonArray();

        for (long seed : new long[]{0L, 1L, -7046029254386353131L, 123456789012345L}) {
            World world = this.open(seed);

            for (int i = 0; i < 64; i++) {
                int x = (i % 8 - 4) * 1021 + i * 7;
                int z = (i / 8 - 4) * 1489 - i * 3;
                JsonArray line = new JsonArray();
                line.add(Long.toString(seed));
                line.add(x);
                line.add(z);
                line.add(world.depth(x, z));
                world.climate(x, z).forEach(line::add);
                line.add(world.height(x, z));

                for (int y : new int[]{-40, 17, 60, 83, 131, 200}) {
                    line.add(y);
                    line.add(world.density(x, y, z));
                }

                all.add(line);
            }
        }

        return all;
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
        private Climate.Sampler structureClimate;
        private BiomeSource biomeSource;
        private StructurePlaces.OfSeed places;

        private World(long seed) {
            this.seed = seed;
            this.wiring = new NoiseWiring(SearchWorlds.this.settings, SearchWorlds.this.noises, seed);
        }

        private DensityFunction prepare(DensityFunction function) {
            return PointReading.prepareRough(this.wiring.wire(function));
        }

        private double depth(int x, int z) {
            if (this.depth == null) {
                this.depth = this.prepare(SearchWorlds.this.router.depth());
            }

            return this.depth.compute(new DensityFunction.SinglePointContext(x, SearchWorlds.this.settings.seaLevel(), z));
        }

        @Override
        public int roughHeight(int x, int z) {
            if (SearchWorlds.this.fast != null && SearchWorlds.this.fast.estimateError() >= 0) {
                return SearchWorlds.this.fastWorlds.get().estimate(this.seed, x, z);
            }

            if (SearchWorlds.this.groupStarts == null) {
                return this.height(x, z);
            }

            int found = Arrays.binarySearch(SearchWorlds.this.groupStarts, this.depth(x, z));
            return SearchWorlds.this.groupHeights[Math.max(0, found >= 0 ? found : -found - 2)];
        }

        @Override
        public int height(int x, int z) {
            if (SearchWorlds.this.fast != null) {
                return SearchWorlds.this.fastWorlds.get().height(this.seed, x, z);
            }

            int solid = SearchWorlds.this.maxY - STEP;

            while (solid > SearchWorlds.this.minY && !this.isSolid(x, solid, z)) {
                solid -= STEP;
            }

            if (solid <= SearchWorlds.this.minY) {
                return SearchWorlds.this.minY;
            }

            int air = solid + STEP;

            // Above flooded caves at the coast, the ground can be a roof of only five blocks.
            int step = solid < SearchWorlds.this.settings.seaLevel() ? ROOF_STEP : ROOF_STEP * 2;

            // Large steps can go straight through a thin roof of a cave, and that roof is the ground to stand on.
            for (int y = Math.min(solid + ROOF, SearchWorlds.this.maxY - STEP); y > solid; y -= step) {
                if (this.isSolid(x, y, z)) {
                    solid = y;
                    air = y + step;
                    break;
                }
            }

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

        @Override
        public SeedSearch.World surface() {
            return SearchWorlds.this.fast != null && SearchWorlds.this.fast.hasSurface() ? new Surface(this) : this;
        }

        private boolean isSolid(int x, int y, int z) {
            return this.density(x, y, z) > 0.0;
        }

        private double density(int x, int y, int z) {
            if (this.density == null) {
                this.density = this.prepare(SearchWorlds.this.router.finalDensity());
            }

            return this.density.compute(new DensityFunction.SinglePointContext(x, y, z));
        }

        private List<Double> climate(int x, int z) {
            NoiseRouter router = this.wiring.wire(SearchWorlds.this.router);
            DensityFunction.SinglePointContext place = new DensityFunction.SinglePointContext(x, SearchWorlds.this.settings.seaLevel(), z);
            return Stream.of(router.temperature(), router.vegetation(), router.continents(), router.erosion(), router.ridges())
                    .map(function -> PointReading.prepareRough(function).compute(place)).toList();
        }

        private BiomeSource biomeSource() {
            if (this.biomeSource == null) {
                this.biomeSource = SearchWorlds.this.biomes.of(this.seed, this.wiring);
            }

            return this.biomeSource;
        }

        @Override
        public String biome(int x, int y, int z) {
            return this.biome(x, y, z, this.climate());
        }

        private Climate.Sampler climate() {
            if (this.climate == null) {
                this.climate = SearchWorlds.this.hasFastClimate ? this.fastClimate() : this.slowClimate();
            }

            return this.climate;
        }

        /**
         * Structures ask for biomes at their real height. Chunks do not: everything that is the same for a whole column is
         * read at height 0 there. Some mods have formulas where that makes a difference.
         */
        private Climate.Sampler structureClimate() {
            if (!Lithostitched.isInstalled()) {
                return this.climate();
            }

            if (this.structureClimate == null) {
                NoiseRouter router = this.wiring.wire(SearchWorlds.this.router);
                this.structureClimate = new Climate.Sampler(PointReading.withoutMarks(router.temperature()), PointReading.withoutMarks(router.vegetation()),
                        PointReading.withoutMarks(router.continents()), PointReading.withoutMarks(router.erosion()), PointReading.withoutMarks(router.depth()),
                        PointReading.withoutMarks(router.ridges()), SearchWorlds.this.settings.spawnTarget());
            }

            return this.structureClimate;
        }

        private Climate.Sampler slowClimate() {
            return PointReading.climate(this.wiring.wire(SearchWorlds.this.router), SearchWorlds.this.settings);
        }

        private Climate.Sampler fastClimate() {
            FastClimate values = new FastClimate(SearchWorlds.this.fastWorlds.get(), this.seed);
            return new Climate.Sampler(values.new Value(0), values.new Value(1), values.new Value(2), values.new Value(3), values.new Value(4), values.new Value(5),
                    SearchWorlds.this.settings.spawnTarget());
        }

        private String biome(int x, int y, int z, Climate.Sampler climate) {
            return this.biomeHolder(x, y, z, climate).unwrapKey().map(key -> key.location().toString()).orElse("");
        }

        /** What the game itself would use for this seed. */
        private RandomState randomState() {
            RandomState state = RandomState.create(SearchWorlds.this.settings, SearchWorlds.this.noises, this.seed);

            if (Lithostitched.isInstalled()) {
                // Some of its formulas still belong to the seed of the world that runs.
                state.router = this.wiring.wire(SearchWorlds.this.router);
                state.sampler = this.structureClimate();
            }

            return state;
        }

        private Holder<Biome> biomeHolder(int x, int y, int z, Climate.Sampler climate) {
            return this.biomeSource().getNoiseBiome(x >> 2, y >> 2, z >> 2, climate);
        }

        @Override
        public double structureDistance(String id, int x, int z, double largest, boolean confirmed) {
            if (this.places == null) {
                this.places = SearchWorlds.this.structures.new OfSeed(this.seed, this.biomeSource(),
                        this::randomState,
                        (blockX, blockZ) -> this.biomeHolder(blockX, this.roughHeight(blockX, blockZ), blockZ, this.structureClimate()));
            }

            return this.places.distance(id, x, z, largest, confirmed);
        }
    }

    /** Only has faster heights. */
    private final class Surface implements SeedSearch.World {
        private final World world;

        private Surface(World world) {
            this.world = world;
        }

        @Override
        public int height(int x, int z) {
            return SearchWorlds.this.fastWorlds.get().surface(this.world.seed, x, z);
        }

        @Override
        public int roughHeight(int x, int z) {
            return this.world.roughHeight(x, z);
        }

        @Override
        public String biome(int x, int y, int z) {
            return this.world.biome(x, y, z);
        }

        @Override
        public double structureDistance(String id, int x, int z, double largest, boolean confirmed) {
            return this.world.structureDistance(id, x, z, largest, confirmed);
        }
    }
}
