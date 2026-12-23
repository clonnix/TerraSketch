package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.core.Holder;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.synth.NormalNoise;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * The Tectonic mod has a formula for noise that players can change in its settings. This writes it with formulas of the
 * game, which anything else understands as well. The one of the mod can also give other results for a single place than
 * for a whole chunk, and only those of chunks end up in worlds.
 */
final class Tectonic {
    private static final String NOISE = "dev.worldgen.tectonic.worldgen.densityfunction.ConfigNoise";

    private Tectonic() {
    }

    /** Null for every other formula. */
    @SuppressWarnings("unchecked")
    static DensityFunction withGameNoise(DensityFunction function) {
        if (!function.getClass().getName().equals(NOISE)) {
            return null;
        }

        try {
            float scale = (float) Lithostitched.read(function, "scale");
            // Either the place is moved before it is scaled, or after that.
            float shiftScale = (boolean) Lithostitched.read(function, "smootherScaling") ? scale : 1.0F;
            return DensityFunctions.shiftedNoise2d(shift(function, "shiftX", shiftScale), shift(function, "shiftZ", shiftScale), scale,
                    (Holder<NormalNoise>) Lithostitched.read(function, "noise"))
                    .mul((float) Lithostitched.read(function, "multiplier")).add((float) Lithostitched.read(function, "offset"));
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("This version of Tectonic is not supported", error);
        }
    }

    private static DensityFunction shift(DensityFunction function, String name, float scale) throws ReflectiveOperationException {
        DensityFunction shift = (DensityFunction) Lithostitched.read(function, name);
        return scale == 1.0F ? shift : shift.mul(scale);
    }

    /** Changes every part of a formula. Returns the given one when there is nothing to change. */
    static DensityFunction withGameNoises(DensityFunction function) {
        Map<DensityFunction, DensityFunction> known = new IdentityHashMap<>();
        return new DfRewriteRule() {
            @Override
            public DensityFunction rewrite(DensityFunction part) {
                DensityFunction done = known.get(part);

                if (done == null) {
                    DensityFunction changed = withGameNoise(part);
                    done = (changed == null ? part : changed).rewriteChildren(this);
                    known.put(part, done);
                }

                return done;
            }
        }.rewrite(function);
    }
}
