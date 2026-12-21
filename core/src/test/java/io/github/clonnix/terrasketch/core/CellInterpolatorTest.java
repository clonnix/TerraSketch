package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.terrain.CellInterpolator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CellInterpolatorTest {
    private final CellInterpolator cells = new CellInterpolator(CellInterpolatorTest::density, 4, 8, -64, 320);

    @Test
    void blendsBetweenAllEightCorners() {
        for (int x = -150; x < 150; x += 11) {
            for (int z = -150; z < 150; z += 7) {
                for (int y = -70; y < 330; y += 5) {
                    assertEquals(blended(x, y, z), this.cells.at(x, y, z), 1.0e-9);
                }
            }
        }
    }

    @Test
    void cornersAreExact() {
        assertEquals(density(-12, 40, 256), this.cells.at(-12, 40, 256));
    }

    private static double density(int x, int y, int z) {
        return 100.0 * Math.sin(x / 9.0) * Math.cos(z / 7.0) - y + 9.0 * Math.sin(y / 11.0);
    }

    private static double blended(int x, int y, int z) {
        int cornerX = Math.floorDiv(x, 4) * 4;
        int cornerY = Math.floorDiv(y, 8) * 8;
        int cornerZ = Math.floorDiv(z, 4) * 4;
        double sum = 0.0;

        for (int corner = 0; corner < 8; corner++) {
            int right = corner & 1;
            int up = corner >> 1 & 1;
            int back = corner >> 2 & 1;
            sum += density(cornerX + right * 4, cornerY + up * 8, cornerZ + back * 4)
                    * weight((x - cornerX) / 4.0, right) * weight((y - cornerY) / 8.0, up) * weight((z - cornerZ) / 4.0, back);
        }

        return sum;
    }

    private static double weight(double position, int side) {
        return side == 1 ? position : 1.0 - position;
    }
}
