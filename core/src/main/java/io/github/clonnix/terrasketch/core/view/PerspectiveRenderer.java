package io.github.clonnix.terrasketch.core.view;

import io.github.clonnix.terrasketch.core.tile.TileCursor;
import io.github.clonnix.terrasketch.core.tile.TileKey;
import io.github.clonnix.terrasketch.core.tile.TileStore;

/**
 * Draws the world from the eye of a camera, one picture column at a time, walking away from the eye and keeping track
 * of the highest pixel so far. Every block within the detail radius is real; cells double in size with the distance.
 */
public final class PerspectiveRenderer {
    private static final double FOCAL_LENGTH = 0.72;
    private static final double SIDE_LIGHT = 0.74;
    private static final int GROUND_LEVEL = 3;
    private static final int HAZE = 0xCCDAE2;
    private static final int SKY = 0x76B2D4;

    private PerspectiveRenderer() {
    }

    /**
     * @param detailRadius  distance in blocks up to which every single block is drawn
     * @param viewDistance  distance in blocks at which the world ends in haze
     */
    public static Frame render(TileStore store, Camera camera, int width, int height, int detailRadius, int viewDistance) {
        int[] pixels = new int[width * height];
        double focal = width * FOCAL_LENGTH;
        double horizon = height * (0.42 + camera.pitch());
        int surface = store.terrain().seaLevel() - 1;

        paintSky(pixels, width, height, horizon);

        double sin = Math.sin(camera.yaw());
        double cos = Math.cos(camera.yaw());
        TileCursor cursor = new TileCursor(store);
        int ground = groundBelow(cursor, camera, surface);

        for (int column = 0; column < width; column++) {
            double offset = (column + 0.5 - width / 2.0) / focal;
            double stepX = sin + cos * offset;
            double stepZ = -cos + sin * offset;
            int lowestFree = height;
            int previous = Integer.MAX_VALUE;
            int nearby = ground;
            double distance = 0.5;

            while (distance < viewDistance && lowestFree > 0) {
                int x = (int) Math.floor(camera.x() + stepX * distance);
                int z = (int) Math.floor(camera.z() + stepZ * distance);
                // Height counts too: from high up, the ground straight below is far away as well.
                double range = Math.hypot(distance, Math.max(0.0, camera.y() - nearby));
                int level = level(range / detailRadius);

                if (cursor.move(level, x, z, range)) {
                    int top = Math.max(cursor.height(), surface);
                    int y = Math.max(0, (int) Math.ceil(horizon + (camera.y() - top - 1) / distance * focal));

                    if (y < lowestFree) {
                        double haze = 1.0 - Math.exp(-1.6 * distance / viewDistance);
                        double light = top > previous && range < detailRadius * 2.0 ? SIDE_LIGHT : 1.0;
                        int color = blend(cursor.color(), light, haze);

                        for (int row = y; row < lowestFree; row++) {
                            pixels[row * width + column] = color;
                        }

                        lowestFree = y;
                    }

                    previous = top;
                    nearby = top;
                } else {
                    previous = Integer.MAX_VALUE;
                }

                distance += Math.max((1 << level) * 0.35, distance * 0.004);
            }
        }

        store.endFrame();
        return new Frame(pixels, width, height);
    }

    private static int groundBelow(TileCursor cursor, Camera camera, int surface) {
        int x = (int) Math.floor(camera.x());
        int z = (int) Math.floor(camera.z());
        return cursor.move(GROUND_LEVEL, x, z, 0.0) ? Math.max(cursor.height(), surface) : surface;
    }

    private static int level(double ratio) {
        if (ratio <= 1.0) {
            return 0;
        }

        return Math.min(TileKey.MAX_LEVEL, 32 - Integer.numberOfLeadingZeros((int) Math.ceil(ratio) - 1));
    }

    private static void paintSky(int[] pixels, int width, int height, double horizon) {
        for (int row = 0; row < height; row++) {
            int color = blend(SKY, 1.0, Math.clamp(row / Math.max(1.0, horizon), 0.0, 1.0));
            java.util.Arrays.fill(pixels, row * width, (row + 1) * width, color);
        }
    }

    private static int blend(int color, double light, double haze) {
        int red = (int) ((color >> 16 & 0xFF) * light * (1.0 - haze) + (HAZE >> 16 & 0xFF) * haze);
        int green = (int) ((color >> 8 & 0xFF) * light * (1.0 - haze) + (HAZE >> 8 & 0xFF) * haze);
        int blue = (int) ((color & 0xFF) * light * (1.0 - haze) + (HAZE & 0xFF) * haze);
        return 0xFF000000 | red << 16 | green << 8 | blue;
    }
}
