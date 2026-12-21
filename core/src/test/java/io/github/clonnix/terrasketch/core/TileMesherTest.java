package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.mesh.Side;
import io.github.clonnix.terrasketch.core.mesh.Texture;
import io.github.clonnix.terrasketch.core.mesh.TileMesher;
import io.github.clonnix.terrasketch.core.tile.TerrainTile;
import io.github.clonnix.terrasketch.core.tile.TileKey;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class TileMesherTest {
    @Test
    void wallsReachExactlyTheNextCell() throws InterruptedException {
        TerrainTile tile = tile();
        double[] wallHeight = new double[1];
        AtomicInteger tops = new AtomicInteger();

        TileMesher.build(tile, (side, texture, tint, minX, minY, minZ, maxX, maxY, maxZ) -> {
            boolean leaves = texture == Texture.LEAVES;

            if (side == Side.UP && !leaves) {
                tops.addAndGet((int) ((maxX - minX) * (maxZ - minZ)));
            }

            if (side == Side.EAST && !leaves && maxX < TerrainTile.SIZE) {
                assertTrue(maxY > minY);
                wallHeight[0] += (maxY - minY) * (maxZ - minZ);
            }
        });

        double expected = 0.0;

        for (int row = 0; row < TerrainTile.SIZE; row++) {
            for (int column = 0; column < TerrainTile.SIZE - 1; column++) {
                expected += Math.max(0, tile.top(column, row) - tile.top(column + 1, row));
            }
        }

        assertEquals(TerrainTile.SIZE * TerrainTile.SIZE, tops.get());
        assertEquals(expected, wallHeight[0], 0.01);
    }

    private static TerrainTile tile() throws InterruptedException {
        try (TileStore store = new TileStore(new HillTerrain(), 1, error -> {
        })) {
            TileKey key = TileKey.at(0, 0, 0);
            store.request(key, 0.0);
            store.endFrame();

            while (store.peek(key) == null) {
                Thread.sleep(2);
            }

            return store.peek(key);
        }
    }
}
