package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.sketch.Sketch;
import io.github.clonnix.terrasketch.core.sketch.Stroke;
import io.github.clonnix.terrasketch.core.sketch.StrokeKind;
import io.github.clonnix.terrasketch.core.sketch.StrokeLine;
import io.github.clonnix.terrasketch.core.sketch.Strictness;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class SketchEditorTest {
    private static final Stroke STROKE = new Stroke(StrokeKind.MOUNTAINS, StrokeKind.MOUNTAINS.standard(), List.of(
            new Stroke.Point(0, 0, 100, Strictness.MAYBE), new Stroke.Point(300, 0, 200, Strictness.EXACT), new Stroke.Point(300, 100, 150, Strictness.CLOSE)));

    @Test
    void linesAreStraightAndKeepTheirHeights() {
        StrokeLine line = new StrokeLine(STROKE.points());
        assertEquals(150, line.at(0.5).height());
        assertEquals(150.0, line.at(0.5).x());
        assertEquals(200, line.at(1.0).height());
        assertArrayEquals(new double[]{0.0, 300.0, 400.0}, line.lengths());
        assertEquals(1.0, line.nearest(310, -10));
        assertEquals(20.0, line.distance(100, 20));
        assertArrayEquals(new double[]{0.0, 1.0 / 3.0, 2.0 / 3.0, 1.0, 2.0}, line.evenly(5), 1.0e-9);
    }

    @Test
    void choosingHowStrictSetsTheUsualLimits() {
        Stroke.Point point = STROKE.points().getFirst().withHeightOff(3).withStrictness(Strictness.STRICT);
        assertEquals(Strictness.STRICT.heightOff(), point.heightOff());
        assertEquals(Strictness.STRICT.placeOff(), point.placeOff());
        assertEquals(100, point.height());
    }

    @Test
    void strokesWithoutAChoiceAskForNothing() {
        Stroke biome = new Stroke(StrokeKind.BIOME, StrokeKind.BIOME.standard(), STROKE.points());
        assertEquals(1, new Sketch(List.of(biome, STROKE)).wishes().strokes().size());
    }
}
