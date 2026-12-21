package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.core.sketch.SketchField;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

/**
 * Changes one of the numbers that biomes are chosen by. Biomes follow from these numbers in every generator that works
 * like vanilla, so drawn land gets a coast, mountains get snowy peaks, and a chosen biome is really that biome.
 */
final class SketchedClimate implements DensityFunction.SimpleFunction {
    private static final String RIVER = "minecraft:river";

    private final DensityFunction natural;
    private final SketchField field;
    private final BiomePoints biomes;
    private final BiomePoints.Number number;
    private final int seaLevel;

    SketchedClimate(DensityFunction natural, SketchField field, BiomePoints biomes, BiomePoints.Number number, int seaLevel) {
        this.natural = natural;
        this.field = field;
        this.biomes = biomes;
        this.number = number;
        this.seaLevel = seaLevel;
    }

    @Override
    public double compute(FunctionContext context) {
        double value = this.natural.compute(context);
        SketchField.Column column = this.field.at(context.blockX(), context.blockZ());

        if (column == null) {
            return value;
        }

        String biome = column.biome() == null && column.river() ? RIVER : column.biome();
        double[] point = biome == null ? null : this.biomes.find(biome);

        if (point != null) {
            return point[this.number.ordinal()];
        }

        return switch (this.number) {
            case CONTINENTS -> this.continents(value, column);
            case EROSION -> this.isPeak(column) ? Math.min(value, -0.85) : this.isSlope(column) ? Math.min(value, -0.5) : value;
            case RIDGES -> this.ridges(value, column);
            default -> value;
        };
    }

    private double continents(double value, SketchField.Column column) {
        boolean wasSea = column.natural() < this.seaLevel - 1;
        boolean isSea = column.height() < this.seaLevel - 1;

        if (isSea) {
            return wasSea ? value : Math.min(value, column.height() < this.seaLevel - 25 ? -0.7 : -0.3);
        }

        double inland = column.mountain() > 0.3 ? 0.2 : column.height() < this.seaLevel + 3 ? -0.15 : 0.0;
        return wasSea || column.mountain() > 0.3 ? Math.max(value, inland) : value;
    }

    /** Peaks are in the middle of this number's range and slopes around it, while rivers are close to zero. */
    private double ridges(double value, SketchField.Column column) {
        return this.isPeak(column) ? Math.copySign(0.66, value) : this.isSlope(column) ? Math.copySign(0.45, value) : value;
    }

    private boolean isPeak(SketchField.Column column) {
        return column.mountain() > 0.5 && column.height() > this.seaLevel + 75;
    }

    private boolean isSlope(SketchField.Column column) {
        return column.mountain() > 0.3 && column.height() > this.seaLevel + 40;
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new SketchedClimate(this.natural.mapAll(visitor), this.field, this.biomes, this.number, this.seaLevel));
    }

    @Override
    public double minValue() {
        return Math.min(-2.0, this.natural.minValue());
    }

    @Override
    public double maxValue() {
        return Math.max(2.0, this.natural.maxValue());
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        throw new UnsupportedOperationException("Drawings are saved in their own file");
    }
}
