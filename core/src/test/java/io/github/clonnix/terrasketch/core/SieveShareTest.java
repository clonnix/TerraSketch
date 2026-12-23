package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.sketch.SieveShare;
import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SieveShareTest {
    private static final double SIFTING = 0.4e-6;
    private static final double LOOKING = 2.4e-6;

    /** @param skill how much the sieve knows about a good seed: 1 puts them all at the top, and 0 anywhere */
    private static SieveShare learn(double skill) {
        SplittableRandom random = new SplittableRandom(5L);
        SieveShare share = new SieveShare();

        for (int batch = 0; batch < 400; batch++) {
            boolean whole = share.isNextWhole();
            int needed = whole ? 0 : share.needed();
            int[] counts = new int[SieveShare.GROUPS];
            int through = 0;

            for (int i = 0; i < 2000; i++) {
                int score = (int) ((0.5 + random.nextDouble() * 0.3) * SieveShare.SCORES);
                counts[score * SieveShare.GROUPS / SieveShare.SCORES]++;
                through += score >= needed ? 1 : 0;
            }

            if (whole) {
                share.addWhole(2000);
            }

            // Most of what is found is not really good, and says nothing.
            for (int i = 0; whole && i < 100; i++) {
                double rank = i < 4 && random.nextDouble() < skill ? random.nextDouble() * 0.04 : random.nextDouble();
                share.addFind(i < 4 ? 0.9 : random.nextDouble() * 0.8, (int) ((0.8 - rank * 0.3) * SieveShare.SCORES) - 1);
            }

            // Starting again takes a moment, which says nothing about the seeds.
            share.add(counts, 2000 * SIFTING * (whole ? 4.0 : 1.0), through, through * LOOKING);
        }

        return share;
    }

    @Test
    void isStrictWhenGoodSeedsAreAtTheTop() {
        SieveShare share = learn(1.0);
        assertTrue(share.helps());
        assertTrue(share.share() < 0.08, () -> "lets " + share.share() + " through");
        assertTrue(share.kept() > 0.8);
        assertEquals(0.8 - share.share() * 0.3, share.needed() / (double) SieveShare.SCORES, 0.01);
    }

    @Test
    void doesNotHelpWhenItKnowsNothing() {
        assertFalse(learn(0.0).helps());
    }

    @Test
    void startsWithABatchThatShowsWhatScoresAreUsual() {
        SieveShare share = new SieveShare();
        assertTrue(share.isNextWhole());
        assertEquals(0, share.needed());
    }
}
