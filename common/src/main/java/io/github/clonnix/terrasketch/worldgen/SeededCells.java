package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.util.InclusiveRange;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;

import java.util.Optional;

/**
 * Cellular noise with a seed of its own: every cell of a grid has a point at a random place, and the result depends on
 * the closest ones. Gives the same numbers as the formula of the Lithostitched library does in a world with that seed.
 */
final class SeededCells implements DensityFunction.SimpleFunction {
    private final Object original;
    private final long seed;
    private final int width;
    private final int height;
    private final float jitter;
    private final String result;
    private final int salt;
    private final DensityFunction condition;
    private final InclusiveRange<Double> allowed;
    private final double fallback;
    private final WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));

    @SuppressWarnings("unchecked")
    SeededCells(Object original, long seed) throws ReflectiveOperationException {
        this.original = original;
        this.seed = seed;
        Object grid = Lithostitched.read(original, "gridDimensions");
        this.width = (int) Lithostitched.read(grid, "horizontal");
        this.height = (int) Lithostitched.read(grid, "vertical");
        this.jitter = (float) Lithostitched.read(original, "jitter");
        this.result = ((Enum<?>) Lithostitched.read(original, "returnType")).name();
        this.salt = (int) Lithostitched.read(original, "salt");
        Object limits = ((Optional<Object>) Lithostitched.read(original, "condition")).orElse(null);
        this.condition = limits == null ? null : (DensityFunction) Lithostitched.read(limits, "function");
        this.allowed = limits == null ? null : (InclusiveRange<Double>) Lithostitched.read(limits, "range");
        this.fallback = limits == null ? 0.0 : (double) Lithostitched.read(limits, "fallbackValue");
    }

    @Override
    public double compute(FunctionContext context) {
        boolean flat = this.height == 0;
        int blockY = flat ? 0 : context.blockY();
        int cellX = Math.floorDiv(context.blockX(), this.width);
        int cellY = flat ? 0 : Math.floorDiv(blockY, this.height);
        int cellZ = Math.floorDiv(context.blockZ(), this.width);
        float first = Float.MAX_VALUE;
        float second = Float.MAX_VALUE;
        float value = 0.0F;
        SinglePointContext firstPoint = null;
        SinglePointContext secondPoint = null;

        for (int x = cellX - 1; x <= cellX + 1; x++) {
            for (int y = flat ? 0 : cellY - 1; y <= (flat ? 0 : cellY + 1); y++) {
                for (int z = cellZ - 1; z <= cellZ + 1; z++) {
                    if (flat) {
                        this.random.setLargeFeatureWithSalt(this.seed, x, z, this.salt);
                    } else {
                        this.random.setSeed(x * 341873128712L + y * 297845856431L + z * 132897987541L + this.seed + this.salt);
                    }

                    int pointX = x * this.width + this.offset(this.width);
                    int pointY = flat ? 0 : y * this.height + this.offset(this.height);
                    int pointZ = z * this.width + this.offset(this.width);
                    float cellValue = this.random.nextFloat();
                    double dx = pointX - context.blockX();
                    double dy = pointY - blockY;
                    double dz = pointZ - context.blockZ();
                    float distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);

                    if (distance < first) {
                        second = first;
                        secondPoint = firstPoint;
                        first = distance;
                        firstPoint = new SinglePointContext(pointX, pointY, pointZ);
                        value = cellValue;
                    } else if (distance < second) {
                        second = distance;
                        secondPoint = new SinglePointContext(pointX, pointY, pointZ);
                    }
                }
            }
        }

        boolean usesFirst = !this.result.equals("DISTANCE_2");
        boolean usesSecond = !this.result.equals("DISTANCE_1") && !this.result.equals("CELL_VALUE");

        if (this.condition != null && (usesFirst && !this.isAllowed(firstPoint) || usesSecond && !this.isAllowed(secondPoint))) {
            return this.fallback;
        }

        return switch (this.result) {
            case "CELL_VALUE" -> value;
            case "DISTANCE_1" -> first;
            case "DISTANCE_2" -> second;
            case "DISTANCE_2_ADD" -> (second + first) * 0.5;
            case "DISTANCE_2_SUB" -> second - first;
            case "DISTANCE_2_MUL" -> second * first * 0.5;
            case "DISTANCE_2_DIV" -> first / second;
            default -> throw new IllegalStateException("Unknown kind of cells: " + this.result);
        };
    }

    private int offset(int size) {
        return this.random.nextIntBetweenInclusive(0, (int) (size * this.jitter));
    }

    private boolean isAllowed(SinglePointContext point) {
        return this.allowed.isValueInRange(this.condition.compute(point));
    }

    @Override
    public double minValue() {
        return ((DensityFunction) this.original).minValue();
    }

    @Override
    public double maxValue() {
        return ((DensityFunction) this.original).maxValue();
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        throw new UnsupportedOperationException("Only exists while the map is open");
    }
}
