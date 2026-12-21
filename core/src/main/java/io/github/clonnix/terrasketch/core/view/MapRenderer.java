package io.github.clonnix.terrasketch.core.view;

import io.github.clonnix.terrasketch.core.tile.TileCursor;
import io.github.clonnix.terrasketch.core.tile.TileKey;
import io.github.clonnix.terrasketch.core.tile.TileStore;

import java.util.Arrays;

/** Draws the world from above. */
public final class MapRenderer {
    private static final int EMPTY = 0xFF17262D;
    /** Makes the middle of the map about as urgent as terrain close to the eye. */
    private static final double URGENCY = 0.03;

    private MapRenderer() {
    }

    public static Frame render(TileStore store, MapView view, int width, int height) {
        int[] pixels = new int[width * height];
        Arrays.fill(pixels, EMPTY);

        int level = Math.clamp((int) Math.floor(Math.log(view.blocksPerPixel()) / Math.log(2.0) + 0.01), 0, TileKey.MAX_LEVEL);
        TileCursor cursor = new TileCursor(store);

        for (int row = 0; row < height; row++) {
            int z = (int) Math.floor(view.blockZ(row + 0.5, height));

            for (int column = 0; column < width; column++) {
                int x = (int) Math.floor(view.blockX(column + 0.5, width));

                if (cursor.move(level, x, z, Math.hypot(column - width / 2.0, row - height / 2.0) * URGENCY)) {
                    pixels[row * width + column] = 0xFF000000 | cursor.color();
                }
            }
        }

        store.endFrame();
        return new Frame(pixels, width, height);
    }
}
