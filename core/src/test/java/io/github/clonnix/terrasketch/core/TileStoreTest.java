package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.terrain.Terrain;
import io.github.clonnix.terrasketch.core.tile.TerrainTile;
import io.github.clonnix.terrasketch.core.tile.TileKey;
import io.github.clonnix.terrasketch.core.tile.TileStore;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.core.view.PerspectiveRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class TileStoreTest {
    private final Queue<Throwable> errors = new ConcurrentLinkedQueue<>();

    @Test
    void buildsWhatIsAskedFor() throws InterruptedException {
        try (TileStore store = new TileStore(new HillTerrain(), 2, this.errors::add)) {
            TileKey key = TileKey.at(0, -1, -1);
            assertNull(store.request(key, 0.0));
            store.endFrame();
            waitUntilIdle(store);

            TerrainTile tile = store.peek(key);
            assertNotNull(tile);
            assertTrue(tile.contains(-1, -1));
            assertEquals(tile.height(tile.index(-1, -1)), store.groundHeight(-1, -1, 0));
        }

        assertTrue(this.errors.isEmpty());
    }

    @Test
    void neighboringLevelsAgreeOnTheGround() throws InterruptedException {
        try (TileStore store = new TileStore(new HillTerrain(), 2, this.errors::add)) {
            store.request(TileKey.at(0, 0, 0), 0.0);
            store.request(TileKey.at(2, 0, 0), 1.0);
            store.endFrame();
            waitUntilIdle(store);

            TerrainTile fine = store.peek(TileKey.at(0, 0, 0));
            TerrainTile coarse = store.peek(TileKey.at(2, 0, 0));

            for (int x = 0; x < 64; x += 4) {
                assertTrue(Math.abs(fine.height(fine.index(x, 32)) - coarse.height(coarse.index(x, 32))) <= 2);
            }
        }
    }

    @Test
    void reportsBrokenTerrainOnce() throws InterruptedException {
        Terrain broken = new Terrain() {
            private final Terrain hills = new HillTerrain();

            @Override
            public int minY() {
                return this.hills.minY();
            }

            @Override
            public int maxY() {
                return this.hills.maxY();
            }

            @Override
            public int seaLevel() {
                return this.hills.seaLevel();
            }

            @Override
            public int cellWidth() {
                return this.hills.cellWidth();
            }

            @Override
            public int cellHeight() {
                return this.hills.cellHeight();
            }

            @Override
            public io.github.clonnix.terrasketch.core.terrain.TerrainSampler openSampler() {
                throw new IllegalStateException("broken");
            }
        };

        try (TileStore store = new TileStore(broken, 1, this.errors::add)) {
            for (int i = 0; i < 3; i++) {
                store.request(new TileKey(3, 0, 0), 0.0);
                store.endFrame();
                waitUntilIdle(store);
            }
        }

        assertEquals(1, this.errors.size());
    }

    @Test
    void viewFillsTheGround() throws InterruptedException {
        try (TileStore store = new TileStore(new HillTerrain(), 2, this.errors::add)) {
            Camera camera = new Camera(110.0, 200.0, 0.0, 0.0, 0.0);
            int revision;

            do {
                revision = store.revision();
                PerspectiveRenderer.render(store, camera, 96, 64, 32, 2000);
                waitUntilIdle(store);
            } while (revision != store.revision());

            int[] pixels = PerspectiveRenderer.render(store, camera, 96, 64, 32, 2000).pixels();
            int bottom = pixels[63 * 96 + 48];
            assertTrue((bottom >> 8 & 0xFF) > (bottom & 0xFF), "The ground should be green");
        }

        assertTrue(this.errors.isEmpty());
    }

    private static void waitUntilIdle(TileStore store) throws InterruptedException {
        while (store.isBusy()) {
            Thread.sleep(2);
        }
    }
}
