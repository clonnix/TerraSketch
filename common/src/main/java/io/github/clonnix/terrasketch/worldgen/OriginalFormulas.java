package io.github.clonnix.terrasketch.worldgen;

import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.NoiseRouter;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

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
        DensityFunction[] parts = {router.barrierNoise(), router.fluidLevelFloodednessNoise(), router.fluidLevelSpreadNoise(),
                router.lavaNoise(), router.temperature(), router.vegetation(), router.continents(), router.erosion(), router.depth(),
                router.ridges(), router.initialDensityWithoutJaggedness(), router.finalDensity(), router.veinToggle(),
                router.veinRidged(), router.veinGap()};

        for (int i = 0; i < parts.length; i++) {
            if (parts[i].getClass().getName().startsWith(C2ME)) {
                parts[i] = decompiled(parts[i]);

                if (parts[i] == null) {
                    return null;
                }
            }
        }

        return new NoiseRouter(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5], parts[6], parts[7], parts[8], parts[9],
                parts[10], parts[11], parts[12], parts[13], parts[14]);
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
