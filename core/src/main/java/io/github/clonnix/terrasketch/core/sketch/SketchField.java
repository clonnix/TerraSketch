package io.github.clonnix.terrasketch.core.sketch;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Works out how a sketch changes the ground. The result for a place only depends on the seed, the sketch and the
 * natural height there, so every chunk can be made on its own. Safe to use from any thread.
 */
public final class SketchField {
    /** Terrain is generated with corners every four blocks, so there is nothing to know in between. */
    private static final int GRID = 4;
    private static final int CACHE = 1 << 12;
    private static final double SMALLEST_RIDGE = 40.0;
    /** Ground that is this much higher on most sides makes a place a hole. */
    private static final int HOLE = 12;
    /** Mountains only change the biome where they are clearly mountains. */
    private static final double SLOPE = 0.12;

    private final int seed;
    private final int seaLevel;
    private final int highest;
    private final Heights natural;
    private final List<Part> parts;
    private final ThreadLocal<Cache> caches = ThreadLocal.withInitial(Cache::new);

    /**
     * @param highest the highest block that the world allows
     * @param natural the height without the sketch
     */
    public SketchField(Sketch sketch, long seed, int seaLevel, int highest, Heights natural) {
        this.seed = Long.hashCode(seed);
        this.seaLevel = seaLevel;
        this.highest = highest;
        this.natural = natural;

        List<Stroke> strokes = sketch.strokes();
        this.parts = IntStream.range(0, strokes.size())
                .mapToObj(i -> new Part(strokes.get(i), new StrokeLine(strokes.get(i).points()), seed, (i + 1) * 7919))
                .sorted(Comparator.comparing(part -> part.stroke.kind()))
                .toList();
    }

    /** What the sketch does around a place, or null where it does nothing. */
    public Column at(int blockX, int blockZ) {
        int x = Math.floorDiv(blockX, GRID) * GRID;
        int z = Math.floorDiv(blockZ, GRID) * GRID;
        boolean touched = false;

        for (Part part : this.parts) {
            if (part.bounds.contains(x, z)) {
                touched = true;
                break;
            }
        }

        if (!touched) {
            return null;
        }

        Cache cache = this.caches.get();
        long key = (long) x << 32 | z & 0xFFFFFFFFL;
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> 52);

        if (!cache.filled[slot] || cache.keys[slot] != key) {
            cache.columns[slot] = this.calculate(x, z);
            cache.keys[slot] = key;
            cache.filled[slot] = true;
        }

        return cache.columns[slot];
    }

    /** How many blocks the ground goes up at a place, negative for down. */
    public int shift(int blockX, int blockZ) {
        Column column = this.at(blockX, blockZ);
        return column == null ? 0 : column.height - column.natural;
    }

    private Column calculate(int x, int z) {
        int ground = this.typicalHeight(x, z);
        State state = new State(ground);

        for (Part part : this.parts) {
            if (part.bounds.contains(x, z)) {
                switch (part.stroke.kind()) {
                    case RIVER -> this.addRiver(state, part, x, z);
                    case CANYON -> this.addCanyon(state, part, x, z);
                    case MOUNTAINS -> this.addMountains(state, part, x, z);
                    default -> this.addArea(state, part, x, z);
                }
            }
        }

        if (!state.changed) {
            return null;
        }

        int height = (int) Math.round(Math.min(state.height, this.highest));
        return new Column(ground, height, state.biome, state.mountain, state.river && height < this.seaLevel - 1);
    }

    /**
     * The height of the ground, or what it is around a hole. Without this, the bottom of a hole would be taken for the
     * surface, and everything above it would be pushed up into a needle.
     */
    private int typicalHeight(int x, int z) {
        Cache cache = this.caches.get();
        int height = this.naturalHeight(cache, x, z);
        int walls = 0;

        for (int i = 0; i < 4; i++) {
            int side = (i & 1) * 2 - 1;
            walls += this.natural.isSolid(i < 2 ? x + side * GRID : x, height + HOLE, i < 2 ? z : z + side * GRID) ? 1 : 0;
        }

        if (walls < 3) {
            return height;
        }

        int[] around = cache.around;
        around[0] = height;
        around[1] = this.naturalHeight(cache, x - GRID, z);
        around[2] = this.naturalHeight(cache, x + GRID, z);
        around[3] = this.naturalHeight(cache, x, z - GRID);
        around[4] = this.naturalHeight(cache, x, z + GRID);
        Arrays.sort(around);
        return around[2];
    }

    private int naturalHeight(Cache cache, int x, int z) {
        long key = (long) x << 32 | z & 0xFFFFFFFFL;
        int slot = (int) (key * 0x9E3779B97F4A7C15L >>> 52);

        if (!cache.heightFilled[slot] || cache.heightKeys[slot] != key) {
            cache.heights[slot] = this.natural.at(x, z);
            cache.heightKeys[slot] = key;
            cache.heightFilled[slot] = true;
        }

        return cache.heights[slot];
    }

    private void addRiver(State state, Part part, int x, int z) {
        Stroke.Shape shape = part.stroke.shape();
        double radius = shape.width() / 2.0;
        double wander = Math.min(60.0, shape.width());
        double px = x + wander * Noise.at(this.seed + part.salt, x / 420.0, z / 420.0);
        double pz = z + wander * Noise.at(this.seed + part.salt + 1, x / 420.0, z / 420.0);
        double outside = part.line.edgeDistance(px, pz, radius, part.numbers());
        double bank = Math.max(shape.edge(), 4.0);
        double water = this.seaLevel - 1.0;

        if (outside >= bank) {
            return;
        }

        state.changed = true;

        if (outside < 0.0) {
            double inside = Math.min(1.0, -outside / Math.max(1.0, radius * part.numbers()[0]));
            double deepest = Math.min(shape.low(), water - 1.0)
                    + (shape.high() - shape.low()) * (0.5 + 0.5 * Noise.at(this.seed + part.salt + 2, x / 60.0, z / 60.0));
            state.height = Math.min(state.height, Math.min(water - 1.0, Noise.lerp(water - 1.0, deepest, Math.sqrt(1.0 - (1.0 - inside) * (1.0 - inside)))));
            state.river = true;
            state.mountain = 0.0;
            state.biome = null;
        } else if (state.height > water) {
            state.height = water + 1.0 + (state.height - water - 1.0) * Noise.smooth(0.0, bank, outside);
        }

        if (shape.biome() != null && outside < bank * 0.6) {
            state.biome = shape.biome();
        }
    }

    private void addCanyon(State state, Part part, int x, int z) {
        Stroke.Shape shape = part.stroke.shape();
        double radius = shape.width() / 2.0;
        double wander = Math.min(160.0, shape.width());
        double px = x + wander * Noise.at(this.seed + part.salt, x / 900.0, z / 900.0);
        double pz = z + wander * Noise.at(this.seed + part.salt + 1, x / 900.0, z / 900.0);
        double outside = part.line.edgeDistance(px, pz, radius, part.numbers());
        double wall = Math.max(shape.edge(), 4.0);
        double shoulder = Math.max(80.0, wall * 1.5);

        if (outside >= wall + shoulder) {
            return;
        }

        state.changed = true;

        // Lifts low land around the canyon, so there is something to cut into.
        double lifted = 1.0 - Noise.smooth(wall + shoulder * 0.35, wall + shoulder, outside);
        double rim = shape.high() + 6.0 * Noise.at(this.seed + part.salt + 4, x / 150.0, z / 150.0);
        double top = Math.max(state.height, Noise.lerp(state.height, rim, lifted));

        if (outside < wall) {
            // A bit of noise makes the wall break into pillars instead of one smooth slope.
            double rough = Math.min(wall * 0.3, 40.0) * (0.5 + 0.5 * Noise.at(this.seed + part.salt + 5, x / 70.0, z / 70.0));
            double up = outside <= 0.0 ? 0.0 : Math.clamp((outside + rough * Noise.smooth(0.0, wall * 0.4, outside)) / wall, 0.0, 1.0);
            state.height = Math.min(top, shape.low() + steps(Math.max(0.0, top - shape.low()) * up));
        } else {
            state.height = top;
        }

        if (shape.biome() != null && outside < wall + shoulder * 0.6) {
            state.biome = shape.biome();
        }
    }

    /** Flat steps with steep faces, like layers of rock. */
    private static double steps(double height) {
        double layer = height / 14.0;
        double whole = Math.floor(layer);
        return (whole + Noise.smooth(0.0, 0.45, layer - whole)) * 14.0;
    }

    private void addMountains(State state, Part part, int x, int z) {
        Stroke.Shape shape = part.stroke.shape();
        double width = shape.width() / 2.0;
        double wander = Math.min(width * 0.12, 60.0);
        double px = x + wander * Noise.at(this.seed + part.salt, x / 240.0, z / 240.0);
        double pz = z + wander * Noise.at(this.seed + part.salt + 1, x / 240.0, z / 240.0);
        double size = Math.clamp(width * 0.5, 50.0, 260.0);
        double ridge = Noise.ridges(this.seed + part.salt + 3, px / size, pz / size, layers(size));
        double[] result = part.numbers();
        // Slopes start at the land around them, so a range on a high plateau is not as steep as one rising from the sea.
        double foot = Math.clamp(state.height, this.seaLevel, Math.max(this.seaLevel, shape.low() - 40.0));
        part.range.at(px, pz, foot, ridge, result);
        double inside = result[1];

        if (inside <= 0.0) {
            return;
        }

        state.changed = true;
        double mountain = foot + result[0];
        double base = state.height < this.seaLevel
                ? Noise.lerp(state.height, this.seaLevel + 2.0, Noise.smooth(0.05, 0.35, inside))
                : state.height;
        // Natural mountains that are even higher stay, because nobody expects this to dig a hole.
        double raised = Math.max(base, mountain);
        state.height = raised;

        if (shape.biome() != null && inside > SLOPE) {
            state.biome = shape.biome();
        } else if (raised > this.seaLevel + 25.0) {
            state.mountain = Math.max(state.mountain, inside);
        }
    }

    /** As many layers of crests as fit without any of them being thinner than real ridges, which would make spikes. */
    private static int layers(double size) {
        return Math.clamp(1 + (int) (Math.log(size / SMALLEST_RIDGE) / Math.log(2.07)), 1, 6);
    }

    private void addArea(State state, Part part, int x, int z) {
        StrokeKind kind = part.stroke.kind();
        Stroke.Shape shape = part.stroke.shape();
        double width = shape.width() / 2.0;
        double wander = Math.min(width * 0.3, 160.0);
        double px = x + wander * Noise.at(this.seed + part.salt, x / 380.0, z / 380.0);
        double pz = z + wander * Noise.at(this.seed + part.salt + 1, x / 380.0, z / 380.0);
        double outside = part.line.edgeDistance(px, pz, width);

        if (outside >= 0.0) {
            return;
        }

        state.changed = true;
        // The edge lies inside of the drawn width, so nothing outside of it changes.
        double strength = Noise.smooth(0.0, Math.clamp(shape.edge(), 1.0, Math.max(1.0, width)), -outside);
        double size = Math.clamp(width * 0.5, 60.0, 260.0);
        double hills = Math.clamp(0.5 + 0.7 * Noise.at(this.seed + part.salt + 7, x / size, z / size)
                + 0.12 * Noise.at(this.seed + part.salt + 8, x / size * 3.1, z / size * 3.1), 0.0, 1.0);
        double target = Noise.lerp(shape.low(), shape.high(), hills * hills * (3.0 - 2.0 * hills));

        switch (kind) {
            case LAND -> state.height = Math.max(state.height, Noise.lerp(state.height, target, strength));
            case HILLS -> state.height = Noise.lerp(state.height, target, strength);
            case SEA -> {
                state.height = Math.min(state.height, Noise.lerp(state.height, Math.min(target, this.seaLevel - 3.0), strength));
                state.mountain *= 1.0 - strength;
            }
            default -> {
            }
        }

        if (shape.biome() != null && (kind == StrokeKind.BIOME || strength > 0.3)) {
            state.biome = shape.biome();
        }
    }

    /** The natural ground. Must be safe to read from any thread. */
    public interface Heights {
        /** The highest solid block. */
        int at(int blockX, int blockZ);

        boolean isSolid(int blockX, int blockY, int blockZ);
    }

    /**
     * @param natural  the highest solid block without the sketch
     * @param height   the highest solid block with the sketch
     * @param biome    the biome that was asked for, or null
     * @param mountain from 0 for none to 1 for the middle of a drawn mountain range
     * @param river    whether this is below the water of a drawn river
     */
    public record Column(int natural, int height, String biome, double mountain, boolean river) {
    }

    private record Part(Stroke stroke, StrokeLine line, Bounds bounds, int salt, Range range, ThreadLocal<double[]> results) {
        private Part(Stroke stroke, StrokeLine line, long seed, int salt) {
            this(stroke, line, Bounds.of(stroke), salt,
                    stroke.kind() == StrokeKind.MOUNTAINS ? Range.of(stroke, line, seed * 31L + salt) : null,
                    ThreadLocal.withInitial(() -> new double[2]));
        }

        /** Room for the results of one calculation, so that nothing has to be created for every column. */
        private double[] numbers() {
            return this.results.get();
        }
    }

    private static final class State {
        private double height;
        private double mountain;
        private boolean river;
        private boolean changed;
        private String biome;

        private State(double height) {
            this.height = height;
        }
    }

    private static final class Cache {
        private final long[] keys = new long[CACHE];
        private final boolean[] filled = new boolean[CACHE];
        private final Column[] columns = new Column[CACHE];
        private final long[] heightKeys = new long[CACHE];
        private final boolean[] heightFilled = new boolean[CACHE];
        private final int[] heights = new int[CACHE];
        private final int[] around = new int[5];
    }
}
