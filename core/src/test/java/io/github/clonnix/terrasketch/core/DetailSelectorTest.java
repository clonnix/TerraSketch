package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.tile.TerrainTile;
import io.github.clonnix.terrasketch.core.tile.TileKey;
import io.github.clonnix.terrasketch.core.view.Camera;
import io.github.clonnix.terrasketch.core.view.DetailSelector;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DetailSelectorTest {
    private static final Camera CAMERA = new Camera(1234.0, 90.0, -777.0, 0.0, 0.0);

    @Test
    void coversEverySpotOnce() {
        List<TileKey> tiles = select(key -> true);

        for (int x = -5000; x < 5000; x += 137) {
            for (int z = -5000; z < 5000; z += 151) {
                assertEquals(1, covering(tiles, x, z), "at " + x + ", " + z);
            }
        }
    }

    @Test
    void staysWithoutGapsWhileFineTilesAreMissing() {
        List<TileKey> tiles = select(key -> key.level() > 0 && (key.level() > 3 || (key.x() + key.z()) % 3 != 0));

        for (int x = -3000; x < 3000; x += 97) {
            assertEquals(1, covering(tiles, x, 500), "at " + x);
        }
    }

    @Test
    void usesSingleBlocksCloseBy() {
        List<TileKey> tiles = select(key -> true);
        assertTrue(tiles.contains(TileKey.at(0, 1234, -777)));
        assertTrue(tiles.size() < 400, "Too many tiles: " + tiles.size());
    }

    private static List<TileKey> select(Predicate<TileKey> ready) {
        List<TileKey> tiles = new ArrayList<>();
        DetailSelector.select(new DetailSelector.Source() {
            @Override
            public boolean prepare(TileKey key, double priority) {
                return ready.test(key);
            }

            @Override
            public int highest(TileKey key) {
                return 80;
            }
        }, CAMERA, 12000.0, tiles::add);
        return tiles;
    }

    private static long covering(List<TileKey> tiles, int x, int z) {
        return tiles.stream().filter(key -> {
            int size = TerrainTile.SIZE * key.cell();
            return x >= key.startX() && x < key.startX() + size && z >= key.startZ() && z < key.startZ() + size;
        }).count();
    }
}
