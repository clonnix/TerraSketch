package io.github.clonnix.terrasketch.worldgen;

import com.google.gson.JsonElement;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import io.github.clonnix.terrasketch.TerraSketch;
import net.minecraft.core.Holder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.levelgen.DensityFunction;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Many terrain mods use the Lithostitched library. It has formulas that remember a single world seed instead of getting
 * one from the game, so other seeds need their own versions of those.
 */
public final class Lithostitched {
    private static final String PACKAGE = "dev.worldgen.lithostitched.";
    private static final String CELLULAR = PACKAGE + "impl.worldgen.densityfunction.CellularDensityFunction";
    private static final String FAST_NOISE = PACKAGE + "impl.worldgen.densityfunction.FastNoiseDensityFunction";
    private static final Class<?> HOOKS = find(PACKAGE + "impl.LithostitchedInternalHooks");
    private static final Map<Class<?>, Parts> PARTS = new ConcurrentHashMap<>();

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

    /** Replaces formulas that remember a seed, also when they are a part of the given one. */
    static DensityFunction withSeed(DensityFunction function, long seed, Map<Object, Object> known) {
        try {
            Object replaced = replace(function, seed, known);

            if (replaced != function) {
                return (DensityFunction) replaced;
            }

            Parts parts = PARTS.computeIfAbsent(function.getClass(), Parts::of);
            Object[] values = null;

            for (int i : parts.formulas) {
                Object part = parts.getters[i].invoke(function);
                Object formula = part instanceof Holder<?> holder && holder.isBound() ? holder.value() : part;

                if (formula instanceof DensityFunction) {
                    Object next = replace(formula, seed, known);

                    if (next != formula) {
                        values = values == null ? parts.read(function) : values;
                        values[i] = part instanceof Holder<?> ? Holder.direct(next) : next;
                    }
                }
            }

            return values == null ? function : (DensityFunction) parts.constructor.newInstance(values);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Could not change the seed of " + function.getClass(), error);
        }
    }

    private static Object replace(Object function, long seed, Map<Object, Object> known) throws ReflectiveOperationException {
        String name = function.getClass().getName();

        if (name.equals(CELLULAR)) {
            return new SeededCells(function, seed);
        }

        if (!name.equals(FAST_NOISE)) {
            return function;
        }

        Parts parts = PARTS.computeIfAbsent(function.getClass(), Parts::of);
        Object[] values = parts.read(function);

        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof Holder<?> holder && !(holder.value() instanceof DensityFunction)) {
                Object config = holder.value();
                Object copy = known.get(config);

                if (copy == null) {
                    copy = copyNoise(config, seed);
                    known.put(config, copy);
                }

                values[i] = Holder.direct(copy);
            }
        }

        return parts.constructor.newInstance(values);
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

    /** How to take a record apart and put it together again. Everything else is left alone. */
    private record Parts(Constructor<?> constructor, Method[] getters, int[] formulas) {
        private static Parts of(Class<?> type) {
            if (!type.isRecord()) {
                return new Parts(null, new Method[0], new int[0]);
            }

            RecordComponent[] components = type.getRecordComponents();
            Class<?>[] types = new Class<?>[components.length];
            Method[] getters = new Method[components.length];
            List<Integer> formulas = new ArrayList<>();

            for (int i = 0; i < components.length; i++) {
                types[i] = components[i].getType();
                getters[i] = components[i].getAccessor();
                getters[i].setAccessible(true);

                if (types[i] == DensityFunction.class || types[i] == Holder.class) {
                    formulas.add(i);
                }
            }

            try {
                Constructor<?> constructor = type.getDeclaredConstructor(types);
                constructor.setAccessible(true);
                return new Parts(constructor, getters, formulas.stream().mapToInt(Integer::intValue).toArray());
            } catch (NoSuchMethodException error) {
                throw new IllegalStateException(error);
            }
        }

        private Object[] read(Object target) throws IllegalAccessException, InvocationTargetException {
            Object[] values = new Object[this.getters.length];

            for (int i = 0; i < values.length; i++) {
                values[i] = this.getters[i].invoke(target);
            }

            return values;
        }
    }
}
