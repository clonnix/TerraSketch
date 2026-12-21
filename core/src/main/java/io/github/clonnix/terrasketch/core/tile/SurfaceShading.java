package io.github.clonnix.terrasketch.core.tile;

import io.github.clonnix.terrasketch.core.terrain.TerrainSampler;

/** Colors for the map and the 3D view. Light comes from the north-west, like on printed maps. */
final class SurfaceShading {
    private static final int ROCK = 0x7E7C7A;
    private static final int DEEP_WATER = 0x12405A;

    private SurfaceShading() {
    }

    static int ground(int surface, double slopeX, double slopeZ) {
        double slope = Math.sqrt(slopeX * slopeX + slopeZ * slopeZ);
        int color = surface & 0xFFFFFF;

        if ((surface & TerrainSampler.KEEP_ON_CLIFFS) == 0) {
            color = mix(color, ROCK, clamp((slope - 0.9) / 0.7));
        }

        double facing = 1.0 / Math.sqrt(1.0 + slope * slope);
        double light = 0.3 + 0.72 * facing + (slopeX * 0.62 + slopeZ * 0.45) * 0.62 * facing;
        return scale(color, Math.max(0.42, Math.min(1.28, light)));
    }

    static int water(int surface, int depth) {
        return mix(surface & 0xFFFFFF, DEEP_WATER, clamp(depth / 45.0) * 0.8);
    }

    static int mix(int from, int to, double amount) {
        int red = (int) (red(from) + (red(to) - red(from)) * amount);
        int green = (int) (green(from) + (green(to) - green(from)) * amount);
        int blue = (int) (blue(from) + (blue(to) - blue(from)) * amount);
        return red << 16 | green << 8 | blue;
    }

    static int scale(int color, double factor) {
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

    private static double clamp(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }
}
