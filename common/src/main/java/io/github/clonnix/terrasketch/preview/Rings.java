package io.github.clonnix.terrasketch.preview;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The chunks of a round area, from the middle to the edge. */
final class Rings {
    private static final Map<Integer, List<int[]>> KNOWN = new ConcurrentHashMap<>();

    private Rings() {
    }

    static List<int[]> around(int radius) {
        return KNOWN.computeIfAbsent(radius, key -> {
            List<int[]> offsets = new ArrayList<>();

            for (int x = -radius - 1; x <= radius + 1; x++) {
                for (int z = -radius - 1; z <= radius + 1; z++) {
                    // Every chunk to draw needs its neighbors, also at the corners of the circle.
                    if (contains(x, z, radius) || touches(x, z, radius - 1)) {
                        offsets.add(new int[]{x, z});
                    }
                }
            }

            offsets.sort(Comparator.comparingInt(offset -> offset[0] * offset[0] + offset[1] * offset[1]));
            return offsets;
        });
    }

    static boolean contains(int x, int z, int radius) {
        return x * x + z * z <= radius * radius;
    }

    private static boolean touches(int x, int z, int radius) {
        for (int i = 0; i < 9; i++) {
            if (contains(x + i % 3 - 1, z + i / 3 - 1, radius)) {
                return true;
            }
        }

        return false;
    }
}
