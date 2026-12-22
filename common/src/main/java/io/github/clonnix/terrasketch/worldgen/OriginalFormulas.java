package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseRouter;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.function.UnaryOperator;

/**
 * Takes the formulas out of a running world. Mods such as Tectonic change them while a world starts, so these can be
 * different from the ones in the settings of the generator. The C2ME mod compiles them, but keeps the original ones.
 */
final class OriginalFormulas {
    private static final String C2ME = "com.ishland.c2me.";

    private OriginalFormulas() {
    }

    /** @return null if they were compiled and the original ones are gone */
    static NoiseRouter of(NoiseRouter router) {
        boolean[] lost = new boolean[1];
        NoiseRouter original = map(router, function -> {
            if (!function.getClass().getName().startsWith(C2ME)) {
                return function;
            }

            DensityFunction found = decompiled(function);
            lost[0] |= found == null;
            return found;
        });
        return lost[0] ? null : original;
    }

    static NoiseRouter map(NoiseRouter router, UnaryOperator<DensityFunction> change) {
        return new NoiseRouter(change.apply(router.barrierNoise()), change.apply(router.fluidLevelFloodednessNoise()),
                change.apply(router.fluidLevelSpreadNoise()), change.apply(router.lavaNoise()), change.apply(router.temperature()),
                change.apply(router.vegetation()), change.apply(router.continents()), change.apply(router.erosion()),
                change.apply(router.depth()), change.apply(router.ridges()), change.apply(router.initialDensityWithoutJaggedness()),
                change.apply(router.finalDensity()), change.apply(router.veinToggle()), change.apply(router.veinRidged()),
                change.apply(router.veinGap()));
    }

    private static DensityFunction decompiled(DensityFunction compiled) {
        for (Class<?> type = compiled.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod("getFallback");
                method.setAccessible(true);
                return (DensityFunction) method.invoke(compiled);
            } catch (NoSuchMethodException error) {
                // Maybe it belongs to the class above.
            } catch (IllegalAccessException | InvocationTargetException error) {
                return null;
            }
        }

        return null;
    }
}
