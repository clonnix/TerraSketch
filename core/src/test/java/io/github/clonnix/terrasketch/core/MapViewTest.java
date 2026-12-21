package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.view.MapView;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MapViewTest {
    private final MapView view = new MapView(120.0, -40.0, 8.0);

    @Test
    void zoomKeepsTheBlockUnderTheMouse() {
        MapView zoomed = this.view.zoomed(0.5, 100.0, 40.0, 480.0, 300.0);
        assertEquals(this.view.blockX(100.0, 480.0), zoomed.blockX(100.0, 480.0), 1.0e-9);
        assertEquals(this.view.blockZ(40.0, 300.0), zoomed.blockZ(40.0, 300.0), 1.0e-9);
    }

    @Test
    void pixelsAndBlocksAreInverse() {
        assertEquals(77.0, this.view.pixelX(this.view.blockX(77.0, 480.0), 480.0), 1.0e-9);
        assertEquals(33.0, this.view.pixelY(this.view.blockZ(33.0, 300.0), 300.0), 1.0e-9);
    }
}
