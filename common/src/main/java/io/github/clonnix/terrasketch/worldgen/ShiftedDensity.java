package io.github.clonnix.terrasketch.worldgen;

import io.github.clonnix.terrasketch.core.sketch.SketchField;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;

/**
 * Moves everything below the surface up or down together with a drawing. That keeps caves, overhangs and the rough
 * shape of the ground, which would be lost if the terrain was replaced.
 */
final class ShiftedDensity implements DensityFunction {
    private static final int ABOVE_GROUND = 2;
    private static final double AIR = -0.1;

    private final DensityFunction natural;
    private final SketchField field;

    ShiftedDensity(DensityFunction natural, SketchField field) {
        this.natural = natural;
        this.field = field;
    }

    /** Shifts the parts that are calculated at the corners of cells, because that is where the game has room for it. */
    static DensityFunction insideCells(DensityFunction density, SketchField field) {
        Injector injector = new Injector(field);
        DensityFunction result = density.mapAll(injector);
        return injector.used ? result : new ShiftedDensity(density, field);
    }

    @Override
    public double compute(FunctionContext context) {
        SketchField.Column column = this.field.at(context.blockX(), context.blockZ());
        int shift = column == null ? 0 : column.height() - column.natural();

        if (shift == 0) {
            return this.natural.compute(context);
        }

        double density = this.natural.compute(shifted(context, shift));

        // Under water the game's numbers are barely below zero, and reading them a little off makes floating blocks.
        // Everything above the ground stays air, as it was.
        return context.blockY() - shift > column.natural() + ABOVE_GROUND ? Math.min(density, AIR) : density;
    }

    @Override
    public void fillArray(double[] values, ContextProvider places) {
        for (int i = 0; i < values.length; i++) {
            FunctionContext context = places.forIndex(i);

            if (this.field.shift(context.blockX(), context.blockZ()) != 0) {
                places.fillAllDirectly(values, this);
                return;
            }
        }

        this.natural.fillArray(values, places);
    }

    private static FunctionContext shifted(FunctionContext context, int shift) {
        return new SinglePointContext(context.blockX(), context.blockY() - shift, context.blockZ());
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new ShiftedDensity(this.natural.mapAll(visitor), this.field));
    }

    @Override
    public double minValue() {
        return this.natural.minValue();
    }

    @Override
    public double maxValue() {
        return this.natural.maxValue();
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        throw new UnsupportedOperationException("Drawings are saved in their own file");
    }

    /** The game shares caches between equal functions. */
    @Override
    public boolean equals(Object other) {
        return other instanceof ShiftedDensity shifted && shifted.field == this.field && shifted.natural.equals(this.natural);
    }

    @Override
    public int hashCode() {
        return this.natural.hashCode() * 31 + 1;
    }

    private static final class Injector implements Visitor {
        private final SketchField field;
        private boolean used;

        private Injector(SketchField field) {
            this.field = field;
        }

        @Override
        public DensityFunction apply(DensityFunction function) {
            if (function instanceof DensityFunctions.MarkerOrMarked marker && marker.type() == DensityFunctions.Marker.Type.Interpolated) {
                this.used = true;
                // Cells inside of cells must not be shifted twice.
                DensityFunction inner = marker.wrapped().mapAll(part -> part instanceof ShiftedDensity shifted ? shifted.natural : part);
                return DensityFunctions.interpolated(new ShiftedDensity(inner, this.field));
            }

            return function;
        }
    }
}
