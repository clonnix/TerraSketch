package io.github.clonnix.terrasketch.preview;

import com.mojang.blaze3d.vertex.QuadInstance;

/** Reads the color of a corner, with transparency in the highest bits and blue in the lowest. */
final class QuadColors {
    private QuadColors() {
    }

    static int of(QuadInstance quad, int corner) {
        return quad.getColor(corner);
    }
}
