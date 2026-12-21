package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.sketch.Bounds;
import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.SketchField;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SketchFieldTest {
    private static final int SEA_LEVEL = 63;
    private static final int GROUND = 80;

    @Test
    void mountainsReachTheHeightThatWasAskedFor() {
        for (long seed = 0; seed < 20; seed++) {
            SketchField field = field(stroke(StrokeKind.MOUNTAINS, 900, 0, 140, 230), seed);
            int highest = 0;

            for (int x = -1500; x <= 1500; x += 4) {
                for (int z = -600; z <= 600; z += 4) {
                    highest = Math.max(highest, GROUND + field.shift(x, z));
                }
            }

            assertTrue(highest <= 230, "seed " + seed + " is too high: " + highest);
            assertTrue(highest >= 218, "seed " + seed + " is too low: " + highest);
        }
    }

    @Test
    void mountainsHaveNoSpikes() {
        for (int width : new int[]{200, 900, 3000}) {
            SketchField field = field(stroke(StrokeKind.MOUNTAINS, width, 0, 140, 230), 7L);
            int steepest = 0;

            for (int x = -1200; x <= 1200; x += 4) {
                for (int z = -width; z <= width; z += 4) {
                    int height = field.shift(x, z);
                    steepest = Math.max(steepest, Math.max(Math.abs(height - field.shift(x + 4, z)), Math.abs(height - field.shift(x, z + 4))));
                }
            }

            // As steep as the steepest natural mountains, which go up about three blocks for every block.
            assertTrue(steepest <= (width < 500 ? 28 : 14), width + " blocks wide has a step of " + steepest);
        }
    }

    @Test
    void rangesOnHighLandAreNotSteeperThanOnLowLand() {
        SketchField.Heights plateau = new SketchField.Heights() {
            @Override
            public int at(int x, int z) {
                return 430;
            }

            @Override
            public boolean isSolid(int x, int y, int z) {
                return y <= 430;
            }
        };
        SketchField field = new SketchField(new Sketch(List.of(stroke(StrokeKind.MOUNTAINS, 900, 0, 599, 663))), 7L, SEA_LEVEL, 900, plateau);
        int steepest = 0;

        for (int x = -1200; x <= 1200; x += 4) {
            for (int z = -900; z <= 900; z += 4) {
                int height = field.shift(x, z);
                steepest = Math.max(steepest, Math.max(Math.abs(height - field.shift(x + 4, z)), Math.abs(height - field.shift(x, z + 4))));
            }
        }

        // These peaks rise further above their land than in the test on low land, so a little steeper is fine.
        assertTrue(steepest <= 20, "A step of " + steepest);
    }

    @Test
    void riversAreWaterAlongTheWholeLineAndAsWideAsAskedFor() {
        SketchField field = field(stroke(StrokeKind.RIVER, 40, 60, 52, 56), 5L);
        int wet = 0;

        for (int x = -900; x <= 900; x += 4) {
            int width = 0;

            for (int z = -200; z <= 200; z += 4) {
                width += GROUND + field.shift(x, z) < SEA_LEVEL - 1 ? 4 : 0;
            }

            assertTrue(width > 0, "The river is interrupted at " + x);
            wet += width;
        }

        // Bends make a river look a little wider when it is measured straight across.
        assertEquals(42.0, wet / 451.0, 8.0);
    }

    @Test
    void canyonsHaveTheirFloorAndTheirRim() {
        SketchField field = field(stroke(StrokeKind.CANYON, 60, 40, 66, 130), 9L);
        int lowest = Integer.MAX_VALUE;
        int highest = 0;

        for (int z = -400; z <= 400; z += 4) {
            lowest = Math.min(lowest, GROUND + field.shift(0, z));
            highest = Math.max(highest, GROUND + field.shift(0, z));
        }

        assertEquals(66, lowest);
        assertEquals(130, highest, 7);
    }

    @Test
    void holesInTheGroundDoNotBecomeNeedles() {
        SketchField field = new SketchField(new Sketch(List.of(stroke(StrokeKind.HILLS, 900, 100, 90, 100))), 3L, SEA_LEVEL, 300, ground(48));

        for (int x = -400; x <= 400; x += 4) {
            assertTrue(field.shift(x, 0) <= 100 - GROUND, "The ground goes up too far at " + x);
        }
    }

    @ParameterizedTest
    @EnumSource(StrokeKind.class)
    void nothingChangesOutsideOfTheBounds(StrokeKind kind) {
        Stroke stroke = new Stroke(kind, kind.standard(), List.of(new Stroke.Point(-900, 0, 1.0), new Stroke.Point(900, 0, 2.0)));
        Bounds bounds = Bounds.of(stroke);

        for (long seed = 0; seed < 5; seed++) {
            SketchField field = field(stroke, seed);

            for (int x = (int) bounds.minX(); x <= bounds.maxX(); x += 8) {
                assertTrue(field.at(x, (int) bounds.minZ() + 8) == null, "The top edge is changed at " + x);
                assertTrue(field.at(x, (int) bounds.maxZ() - 8) == null, "The bottom edge is changed at " + x);
            }
        }
    }

    /** Flat ground, with a deep hole in every square of the given size unless that is zero. */
    private static SketchField.Heights ground(int holes) {
        return new SketchField.Heights() {
            @Override
            public int at(int x, int z) {
                return holes > 0 && Math.floorMod(x, holes) == 0 && Math.floorMod(z, holes) == 0 ? -40 : GROUND;
            }

            @Override
            public boolean isSolid(int x, int y, int z) {
                return y <= this.at(x, z);
            }
        };
    }

    private static SketchField field(Stroke stroke, long seed) {
        return new SketchField(new Sketch(List.of(stroke)), seed, SEA_LEVEL, 300, ground(0));
    }

    private static Stroke stroke(StrokeKind kind, double width, double edge, int low, int high) {
        return new Stroke(kind, new Stroke.Shape(width, edge, low, high, null),
                List.of(new Stroke.Point(-1000, 0, 1.0), new Stroke.Point(0, 0, 1.0), new Stroke.Point(1000, 0, 1.0)));
    }
}
