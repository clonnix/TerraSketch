package io.github.clonnix.terrasketch.core.tile;

import io.github.clonnix.terrasketch.core.terrain.Surface;

/** Colors for the map. Light comes from the north-west, like on printed maps. */
final class MapColors {
    private static final int SAND = 0xDBCFA3;
    private static final int SNOW = 0xF4F9FB;
    private static final int STONE = 0x858585;
    private static final int TERRACOTTA = 0xB4663A;
    private static final int DEEP_WATER = 0x12305A;

    /** Tints are mixed with gray textures in the game, which makes them this much darker. */
    private static final double GRASS_TEXTURE = 0.74;
    private static final double LEAVES_TEXTURE = 0.55;
    private static final double WATER_TEXTURE = 0.85;

    private MapColors() {
    }

    static int of(long surface, boolean covered, double slopeX, double slopeZ, int depth) {
        if (depth > 0) {
            return mix(scale(Surface.tint(surface), WATER_TEXTURE), DEEP_WATER, Math.min(1.0, depth / 45.0) * 0.7);
        }

        int color = covered ? scale(Surface.leaves(surface), LEAVES_TEXTURE) : switch (Surface.ground(surface)) {
            case GRASS -> scale(Surface.tint(surface), GRASS_TEXTURE);
            case SAND -> SAND;
            case SNOW -> SNOW;
            case STONE -> STONE;
            case TERRACOTTA -> TERRACOTTA;
            case WATER -> scale(Surface.tint(surface), WATER_TEXTURE);
        };

        double facing = 1.0 / Math.sqrt(1.0 + slopeX * slopeX + slopeZ * slopeZ);
        double light = 0.3 + 0.72 * facing + (slopeX * 0.62 + slopeZ * 0.45) * 0.62 * facing;
        return scale(color, Math.max(0.42, Math.min(1.28, light)));
    }

    private static int mix(int from, int to, double amount) {
        int red = (int) (red(from) + (red(to) - red(from)) * amount);
        int green = (int) (green(from) + (green(to) - green(from)) * amount);
        int blue = (int) (blue(from) + (blue(to) - blue(from)) * amount);
        return red << 16 | green << 8 | blue;
    }

    private static int scale(int color, double factor) {
        int red = Math.min(255, (int) (red(color) * factor));
        int green = Math.min(255, (int) (green(color) * factor));
        int blue = Math.min(255, (int) (blue(color) * factor));
        return red << 16 | green << 8 | blue;
    }

    private static int red(int color) {
        return color >> 16 & 0xFF;
    }

    private static int green(int color) {
        return color >> 8 & 0xFF;
    }

    private static int blue(int color) {
        return color & 0xFF;
    }
}
