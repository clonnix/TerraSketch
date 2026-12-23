package io.github.clonnix.terrasketch.preview;

import com.mojang.blaze3d.vertex.QuadInstance;

/** Reads the color of a corner, with transparency in the highest bits and blue in the lowest. */
final class QuadColors {
    private QuadColors() {
    }

    static int of(QuadInstance quad, int corner) {
        return shade(quad.getColor(), quad.getBrightness(corner));
    }

    /** Makes a color darker, with a brightness of up to 255. */
    static int shade(int color, int brightness) {
        return color & 0xFF000000 | part(color >> 16, brightness) << 16 | part(color >> 8, brightness) << 8 | part(color, brightness);
    }

    private static int part(int color, int brightness) {
        return (color & 0xFF) * brightness / 255;
    }
}
