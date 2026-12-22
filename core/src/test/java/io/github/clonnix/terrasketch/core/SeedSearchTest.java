package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.sketch.SeedSearch;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.Strictness;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(60)
class SeedSearchTest {
    private static final Sketch SKETCH = new Sketch(List.of(
            stroke(StrokeKind.SEA, new Stroke.Shape(600, 0, 0, 0, null), 0, 0, 42, Strictness.EXACT),
            stroke(StrokeKind.BIOME, new Stroke.Shape(300, 0, 0, 0, "test:wanted"), 1200, 0, 0, Strictness.STRICT),
            stroke(StrokeKind.STRUCTURE, new Stroke.Shape(200, 0, 0, 0, "test:tower"), 1200, 900, 0, Strictness.STRICT)));

    /** Every seed has a lake, a biome and a tower, but only a few in fifty have them at the right distances. */
    @Test
    void findsTheOneThatIsExactlyRight() throws InterruptedException {
        SeedSearch.Match match = search(1.0);
        assertEquals(1.0, match.score(), 1.0e-9);
        assertTrue(Math.floorMod(match.seed(), 50) <= 4, "Not a good seed: " + match.seed());
        assertEquals(700, match.moveX(), 160);
        assertEquals(-300, match.moveZ(), 160);
    }

    @Test
    void stopsAtTheCutoff() throws InterruptedException {
        assertTrue(search(0.5).score() >= 0.5);
    }

    private static SeedSearch.Match search(double cutoff) throws InterruptedException {
        try (SeedSearch search = search(SKETCH, cutoff)) {
            while (!search.isDone()) {
                Thread.sleep(5);
            }

            return search.best();
        }
    }

    private static Stroke stroke(StrokeKind kind, Stroke.Shape shape, double x, double z, int height, Strictness strictness) {
        return new Stroke(kind, shape, List.of(new Stroke.Point(x, z, height, strictness)));
    }

    /** Nothing is as high as the point wants. A maybe is fine with that, a strict point is not. */
    @Test
    void strictPointsRuleWorldsOut() throws InterruptedException {
        for (Strictness strictness : Strictness.values()) {
            Sketch sketch = new Sketch(List.of(stroke(StrokeKind.HILLS, new Stroke.Shape(100, 0, 0, 0, null), 0, 0, 160, strictness)));

            try (SeedSearch search = search(sketch, 1.0)) {
                while (search.triedSeeds() < 300) {
                    Thread.sleep(5);
                }

                assertEquals(!strictness.isRequired(), search.best().complete(), strictness.name());
                SeedSearch.PointReport point = search.report(search.best()).getFirst().points().getFirst();
                assertEquals(80, point.height());
                assertFalse(point.right());
            }
        }
    }

    private static SeedSearch search(Sketch sketch, double cutoff) {
        return new SeedSearch(sketch, 63, cutoff, FakeWorld::new, 2, error -> {
            throw new AssertionError(error);
        });
    }

    private record FakeWorld(long seed) implements SeedSearch.World {
        private int wrong() {
            return Math.floorMod(this.seed, 50) * 40;
        }

        @Override
        public int height(int x, int z) {
            return Math.hypot(x - 700, z + 300) < 340 ? 42 : 80;
        }

        @Override
        public int roughHeight(int x, int z) {
            return this.height(x, z) + 3;
        }

        @Override
        public String biome(int x, int y, int z) {
            return Math.hypot(x - 1900 - this.wrong(), z + 300) < 200 ? "test:wanted" : "test:other";
        }

        @Override
        public double structureDistance(String id, int x, int z, double largest, boolean confirmed) {
            return Math.min(largest, Math.hypot(x - 1900, z - 600 - this.wrong()));
        }
    }
}
