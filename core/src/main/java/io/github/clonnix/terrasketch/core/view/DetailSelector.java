package io.github.clonnix.terrasketch.core.view;

import io.github.clonnix.terrasketch.core.tile.TerrainTile;
import io.github.clonnix.terrasketch.core.tile.TileKey;

import java.util.function.Consumer;

/**
 * Chooses which tiles to draw around the eye: fine ones close by and coarser ones further away, without gaps or
 * overlaps. A tile is only replaced by finer ones once all four of those are ready.
 */
public final class DetailSelector {
    /** Tiles closer than this many times their own size are split. */
    private static final double SPLIT_DISTANCE = 1.6;

    private final Source source;
    private final Consumer<TileKey> output;
    private final Camera camera;
    private final double viewDistance;

    private DetailSelector(Source source, Consumer<TileKey> output, Camera camera, double viewDistance) {
        this.source = source;
        this.output = output;
        this.camera = camera;
        this.viewDistance = viewDistance;
    }

    public static void select(Source source, Camera camera, double viewDistance, Consumer<TileKey> output) {
        int level = 0;

        while (level < TileKey.MAX_LEVEL && (long) TerrainTile.SIZE << level < viewDistance) {
            level++;
        }

        DetailSelector selector = new DetailSelector(source, output, camera, viewDistance);
        TileKey center = TileKey.at(level, (int) Math.floor(camera.x()), (int) Math.floor(camera.z()));

        for (int i = 0; i < 9; i++) {
            selector.visit(new TileKey(level, center.x() + i % 3 - 1, center.z() + i / 3 - 1));
        }
    }

    private void visit(TileKey key) {
        double size = (double) TerrainTile.SIZE * key.cell();
        double distance = this.distance(key, size);

        if (distance > this.viewDistance) {
            return;
        }

        boolean ready = this.source.prepare(key, priority(key, distance));

        if (key.level() > 0 && distance < size * SPLIT_DISTANCE) {
            boolean split = true;

            for (int i = 0; i < 4; i++) {
                TileKey child = child(key, i);
                split &= this.source.prepare(child, priority(child, this.distance(child, size / 2.0)));
            }

            if (split) {
                for (int i = 0; i < 4; i++) {
                    this.visit(child(key, i));
                }

                return;
            }
        }

        if (ready) {
            this.output.accept(key);
        }
    }

    private static TileKey child(TileKey key, int number) {
        return new TileKey(key.level() - 1, key.x() * 2 + (number & 1), key.z() * 2 + (number >> 1));
    }

    private double distance(TileKey key, double size) {
        double dx = Math.max(0.0, Math.abs(this.camera.x() - key.startX() - size / 2.0) - size / 2.0);
        double dz = Math.max(0.0, Math.abs(this.camera.z() - key.startZ() - size / 2.0) - size / 2.0);
        double dy = Math.max(0.0, this.camera.y() - this.source.highest(key));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Coarse tiles come first, because they fill the view quickly. */
    private static double priority(TileKey key, double distance) {
        return distance / (TerrainTile.SIZE * key.cell()) + (TileKey.MAX_LEVEL - key.level()) * 0.5;
    }

    /** The tiles that can be drawn. */
    public interface Source {
        /** Asks for a tile and tells whether it can be drawn right now. */
        boolean prepare(TileKey key, double priority);

        /** The highest block of a tile, or a guess when the tile is not ready. */
        int highest(TileKey key);
    }
}
