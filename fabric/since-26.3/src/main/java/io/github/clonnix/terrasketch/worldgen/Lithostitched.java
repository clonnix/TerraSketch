package io.github.clonnix.terrasketch.worldgen;

import com.google.gson.JsonElement;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import io.github.clonnix.terrasketch.TerraSketch;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Many terrain mods use the Lithostitched library. It has formulas that remember a single world seed instead of getting
 * one from the game, so other seeds need their own versions of those.
 */
public final class Lithostitched {
    private static final String PACKAGE = "dev.worldgen.lithostitched.";
    private static final String CELLULAR = PACKAGE + "impl.worldgen.densityfunction.CellularDensityFunction";
    private static final String FAST_NOISE = PACKAGE + "impl.worldgen.densityfunction.FastNoiseFunction";
    private static final String MERGED = PACKAGE + "impl.worldgen.densityfunction.marker.MergedFunction";
    private static final Class<?> HOOKS = find(PACKAGE + "impl.LithostitchedInternalHooks");

    private Lithostitched() {
    }

    private static Class<?> find(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException error) {
            return null;
        }
    }

    static boolean isInstalled() {
        return HOOKS != null;
    }

    /** The library only notices the kinds of servers that the game itself has, so it has to be told about others. */
    public static void onServerAboutToStart(MinecraftServer server) {
        if (HOOKS != null) {
            try {
                HOOKS.getMethod("onServerAboutToStart", MinecraftServer.class).invoke(null, server);
            } catch (ReflectiveOperationException error) {
                TerraSketch.LOGGER.warn("This version of Lithostitched is not supported, some mods may look different", error);
            }
        }
    }

    /** The library keeps what mods changed next to the original, and would only write down the original. Null for every other formula. */
    static DensityFunction withChanges(DensityFunction function) {
        if (!function.getClass().getName().equals(MERGED)) {
            return null;
        }

        try {
            return (DensityFunction) read(function, "full");
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("This version of Lithostitched is not supported", error);
        }
    }

    /** Replaces formulas that remember a seed. Returns the given one when there are none. */
    static DensityFunction withSeed(DensityFunction function, long seed) {
        Map<DensityFunction, DensityFunction> known = new IdentityHashMap<>();
        Map<Object, Object> noises = new IdentityHashMap<>();
        return new DfRewriteRule() {
            @Override
            public DensityFunction rewrite(DensityFunction part) {
                DensityFunction done = known.get(part);

                if (done == null) {
                    DensityFunction game = Tectonic.withGameNoise(part);
                    done = replace((game == null ? part : game).rewriteChildren(this), seed, noises);
                    known.put(part, done);
                }

                return done;
            }
        }.rewrite(function);
    }

    private static DensityFunction replace(DensityFunction function, long seed, Map<Object, Object> noises) {
        String name = function.getClass().getName();

        try {
            if (name.equals(CELLULAR)) {
                return new SeededCells(function, seed);
            }

            if (!name.equals(FAST_NOISE)) {
                return function;
            }

            RecordComponent[] components = function.getClass().getRecordComponents();
            Class<?>[] types = new Class<?>[components.length];
            Object[] values = new Object[components.length];

            for (int i = 0; i < components.length; i++) {
                types[i] = components[i].getType();
                values[i] = components[i].getAccessor().invoke(function);

                if (values[i] instanceof Holder<?> holder) {
                    Object config = holder.value();
                    Object copy = noises.get(config);

                    if (copy == null) {
                        copy = copyNoise(config, seed);
                        noises.put(config, copy);
                    }

                    values[i] = Holder.direct(copy);
                }
            }

            Constructor<?> constructor = function.getClass().getDeclaredConstructor(types);
            return (DensityFunction) constructor.newInstance(values);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Could not change the seed of " + name, error);
        }
    }

    /** Written to JSON and read again, because that is the only way to copy every type of it. */
    @SuppressWarnings("unchecked")
    private static Object copyNoise(Object config, long seed) throws ReflectiveOperationException {
        Class<?> type = config.getClass();

        while (!type.getSimpleName().equals("FastNoiseConfig")) {
            type = type.getSuperclass();
        }

        Codec<Object> codec = (Codec<Object>) type.getField("CODEC").get(null);
        JsonElement json = codec.encodeStart(JsonOps.INSTANCE, config).getOrThrow();
        Object copy = codec.parse(JsonOps.INSTANCE, json).getOrThrow();
        type.getMethod("bind", long.class).invoke(copy, seed);
        return copy;
    }

    static Object read(Object target, String name) throws ReflectiveOperationException {
        Method method = target.getClass().getMethod(name);
        method.setAccessible(true);
        return method.invoke(target);
    }

    static Field field(Class<?> type, String name) throws NoSuchFieldException {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
