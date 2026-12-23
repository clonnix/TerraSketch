package io.github.clonnix.terrasketch.worldgen;

import com.mojang.serialization.MapCodec;
import net.minecraft.core.BlockPos;
import net.minecraft.util.InclusiveRange;
import net.minecraft.util.Interval;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.DistanceMetric;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;

import java.util.Optional;

/**
 * Cellular noise with a seed of its own: every cell of a grid has a point at a random place, and the result depends on
 * the closest ones. Gives the same numbers as the formula of the Lithostitched library does in a world with that seed.
 */
final class SeededCells implements DensityFunction {
    private final DensityFunction original;
    private final long seed;
    private final int width;
    private final int height;
    private final DistanceMetric metric;
    private final float jitter;
    private final String result;
    private final int salt;
    /** Null when every cell counts. */
    private final DensityFunction condition;
    private final InclusiveRange<Float> allowed;
    private final float fallback;

    @SuppressWarnings("unchecked")
    SeededCells(DensityFunction original, long seed) throws ReflectiveOperationException {
        this.original = original;
        this.seed = seed;
        Object grid = Lithostitched.read(original, "gridDimensions");
        this.width = (int) Lithostitched.read(grid, "horizontal");
        this.height = (int) Lithostitched.read(grid, "vertical");
        this.metric = (DistanceMetric) Lithostitched.read(original, "metric");
        this.jitter = (float) Lithostitched.read(original, "jitter");
        this.result = ((Enum<?>) Lithostitched.read(original, "returnType")).name();
        this.salt = (int) Lithostitched.read(original, "salt");
        Object limits = ((Optional<Object>) Lithostitched.read(original, "condition")).orElse(null);
        this.condition = limits == null ? null : (DensityFunction) Lithostitched.read(limits, "function");
        this.allowed = limits == null ? null : (InclusiveRange<Float>) Lithostitched.read(limits, "range");
        this.fallback = limits == null ? 0.0F : (float) Lithostitched.read(limits, "fallbackValue");
    }

    private SeededCells(SeededCells from, DensityFunction condition) {
        this.original = from.original;
        this.seed = from.seed;
        this.width = from.width;
        this.height = from.height;
        this.metric = from.metric;
        this.jitter = from.jitter;
        this.result = from.result;
        this.salt = from.salt;
        this.condition = condition;
        this.allowed = from.allowed;
        this.fallback = from.fallback;
    }

    @Override
    public DensitySampler compileSampler(CompileContext context) {
        return new Sampler(this.condition == null ? null : this.condition.compileSampler(context));
    }

    @Override
    public DensityFunction rewriteChildren(DfRewriteRule rule) {
        DensityFunction changed = this.condition == null ? null : rule.rewrite(this.condition);
        return changed == this.condition ? this : new SeededCells(this, changed);
    }

    @Override
    public Interval range() {
        return this.original.range();
    }

    @Override
    public int domainAxes() {
        return this.original.domainAxes();
    }

    @Override
    public MapCodec<? extends DensityFunction> codec() {
        throw new UnsupportedOperationException("Only exists while the map is open");
    }

    private final class Sampler implements DensitySampler {
        private final DensitySampler condition;

        private Sampler(DensitySampler condition) {
            this.condition = condition;
        }

        @Override
        public void sampleVolume(SamplerContext context, DensityBuffer output, DensityVolume volume) {
            DensitySampler.sampleVolumeNaive(context, output, volume, this);
        }

        @Override
        public float sampleValue(SamplerContext context, int blockX, int blockY, int blockZ) {
            SeededCells cells = SeededCells.this;
            WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
            boolean flat = cells.height == 0;
            int cellX = Math.floorDiv(blockX, cells.width);
            int cellY = flat ? 0 : Math.floorDiv(blockY, cells.height);
            int cellZ = Math.floorDiv(blockZ, cells.width);
            float first = Float.MAX_VALUE;
            float second = Float.MAX_VALUE;
            float value = Float.MAX_VALUE;
            BlockPos firstPoint = null;
            BlockPos secondPoint = null;

            for (int x = cellX - 1; x <= cellX + 1; x++) {
                for (int y = flat ? 0 : cellY - 1; y <= (flat ? 0 : cellY + 1); y++) {
                    for (int z = cellZ - 1; z <= cellZ + 1; z++) {
                        if (flat) {
                            random.setLargeFeatureWithSalt(cells.seed, x, z, cells.salt);
                        } else {
                            random.setSeed(x * 341873128712L + y * 297845856431L + z * 132897987541L + cells.seed + cells.salt);
                        }

                        int pointX = x * cells.width + this.offset(random, cells.width);
                        int pointY = flat ? 0 : y * cells.height + this.offset(random, cells.height);
                        int pointZ = z * cells.width + this.offset(random, cells.width);
                        float cellValue = random.nextFloat();
                        float distance = flat ? cells.metric.compute(pointX - blockX, pointZ - blockZ)
                                : cells.metric.compute(pointX - blockX, pointY - blockY, pointZ - blockZ);

                        if (distance < first) {
                            second = first;
                            secondPoint = firstPoint;
                            first = distance;
                            firstPoint = new BlockPos(pointX, pointY, pointZ);
                            value = cellValue;
                        } else if (distance < second) {
                            second = distance;
                            secondPoint = new BlockPos(pointX, pointY, pointZ);
                        }
                    }
                }
            }

            if (this.condition != null && !cells.result.equals("CELL_VALUE")
                    && (!cells.result.equals("DISTANCE_2") && !this.isAllowed(context, firstPoint)
                    || !cells.result.equals("DISTANCE_1") && !this.isAllowed(context, secondPoint))) {
                return cells.fallback;
            }

            return switch (cells.result) {
                case "CELL_VALUE" -> value;
                case "DISTANCE_1" -> first;
                case "DISTANCE_2" -> second;
                case "DISTANCE_2_ADD" -> (second + first) * 0.5F;
                case "DISTANCE_2_SUB" -> second - first;
                case "DISTANCE_2_MUL" -> second * first * 0.5F;
                case "DISTANCE_2_DIV" -> first / second;
                default -> throw new IllegalStateException("Unknown kind of cells: " + cells.result);
            };
        }

        private int offset(WorldgenRandom random, int size) {
            return random.nextIntBetweenInclusive(0, (int) (size * SeededCells.this.jitter));
        }

        private boolean isAllowed(SamplerContext context, BlockPos point) {
            return SeededCells.this.allowed.isValueInRange(this.condition.sampleValue(context, point.getX(), point.getY(), point.getZ()));
        }
    }
}
