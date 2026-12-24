package io.github.clonnix.terrasketch.core;

import io.github.clonnix.terrasketch.core.sketch.SieveShare;
import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SieveShareTest {
    private static final double SIFTING = 0.4e-6;
    private static final double CHECKING = 2.0e-6;
    private static final double LOOKING = 2.4e-6;

    /**
     * @param skill     how much the sieve knows about a good seed: 1 puts them all at the top, and 0 anywhere
     * @param fineSkill the same for the second one, or less than zero when there is none
     */
    private static SieveShare learn(double skill, double fineSkill) {
        SplittableRandom random = new SplittableRandom(5L);
        boolean hasFine = fineSkill >= 0.0;
        SieveShare share = new SieveShare(hasFine, 8000.0);

        for (int batch = 0; batch < 400; batch++) {
            boolean whole = share.isNextWhole();
            int needed = whole ? 0 : share.needed();
            int neededFine = whole ? 0 : share.neededFine();
            int[] counts = new int[SieveShare.GROUPS];
            int[] both = new int[SieveShare.BOTH * SieveShare.BOTH];
            int through = 0;
            int left = 0;

            for (int i = 0; i < 2000; i++) {
                int score = score(random.nextDouble());
                int fine = score(random.nextDouble());
                counts[score * SieveShare.GROUPS / SieveShare.SCORES]++;
                both[score * SieveShare.BOTH / SieveShare.SCORES * SieveShare.BOTH + fine * SieveShare.BOTH / SieveShare.SCORES]++;
                through += score >= needed ? 1 : 0;
                left += score >= needed && fine >= neededFine ? 1 : 0;
            }

            if (whole) {
                share.addWhole(2000, both);
            }

            // Most of what is found is not really good, and says nothing.
            for (int i = 0; whole && i < 100; i++) {
                boolean good = i < 4;
                share.addFind(good ? 0.9 : random.nextDouble() * 0.8, score(rank(random, good ? skill : 0.0)), score(rank(random, good ? fineSkill : 0.0)));
            }

            // Starting again takes a moment, which says nothing about the seeds.
            share.add(counts, 2000 * SIFTING * (whole ? 4.0 : 1.0), through, hasFine ? through * CHECKING : 0.0, left, left * LOOKING);
        }

        return share;
    }

    private static double rank(SplittableRandom random, double skill) {
        return random.nextDouble() < skill ? random.nextDouble() * 0.04 : random.nextDouble();
    }

    private static int score(double rank) {
        return (int) ((0.8 - rank * 0.3) * SieveShare.SCORES) - 1;
    }

    @Test
    void isStrictWhenGoodSeedsAreAtTheTop() {
        SieveShare share = learn(1.0, -1.0);
        assertTrue(share.helps());
        assertTrue(share.share() < 0.08, () -> "lets " + share.share() + " through");
        assertTrue(share.kept() > 0.8);
        assertEquals(0.8 - share.share() * 0.3, share.needed() / (double) SieveShare.SCORES, 0.01);
        assertEquals(0, share.neededFine());
    }

    @Test
    void doesNotHelpWhenItKnowsNothing() {
        assertFalse(learn(0.0, -1.0).helps());
    }

    @Test
    void letsTheFineSieveDoWhatItIsBetterAt() {
        SieveShare share = learn(0.5, 1.0);
        // The first one loses half of them when it is strict, so what matters is the second one.
        assertTrue(share.fineShare() < share.share() * 0.2, () -> share.fineShare() + " of " + share.share());
        // Both scores are independent here, so this many of those that got through the first one are left.
        assertEquals(0.8 - share.fineShare() / share.share() * 0.3, share.neededFine() / (double) SieveShare.SCORES, 0.01);
        assertTrue(share.kept() > 0.4);
    }

    @Test
    void letsEverythingThroughAFineSieveThatKnowsNothing() {
        SieveShare share = learn(1.0, 0.0);
        assertTrue(share.share() < 0.1);
        assertTrue(share.fineShare() > share.share() * 0.8, () -> share.fineShare() + " of " + share.share());
    }

    @Test
    void startsWithABatchThatShowsWhatScoresAreUsual() {
        SieveShare share = new SieveShare(true, 8000.0);
        assertTrue(share.isNextWhole());
        assertEquals(0, share.needed());
        assertEquals(0, share.neededFine());
    }

    @Test
    void learnsForASmallPartOfTheTime() {
        SieveShare share = new SieveShare(true, 8000.0);
        int[] counts = new int[SieveShare.GROUPS];
        counts[0] = 1000;
        share.add(counts, 1.0, 1, 1.0, 1, 1.0);
        double learning = 0.0;
        double all = 0.0;

        for (int i = 0; i < 1000; i++) {
            boolean whole = share.isNextWhole();
            double time = whole ? 0.02 : 0.01;
            share.addTime(time, whole);
            learning += whole ? time : 0.0;
            all += time;
        }

        double part = learning / all;
        assertTrue(part > 0.08 && part < 0.12, () -> "it takes " + part);
    }

    @Test
    void onlyLetsEnoughThroughWhenManySeedsArePerfect() {
        SplittableRandom random = new SplittableRandom(7L);
        SieveShare share = new SieveShare(true, 8000.0);

        for (int batch = 0; batch < 200; batch++) {
            boolean whole = share.isNextWhole();
            int[] counts = new int[SieveShare.GROUPS];
            int[] both = new int[SieveShare.BOTH * SieveShare.BOTH];
            int most = whole ? 1000 : share.most(1000);
            int through = 0;

            for (int i = 0; i < 1000; i++) {
                // Every fifth seed has everything that was drawn.
                int score = random.nextInt(5) == 0 ? SieveShare.SCORES - 1 : random.nextInt(SieveShare.SCORES / 2);
                counts[score * SieveShare.GROUPS / SieveShare.SCORES]++;
                both[score * SieveShare.BOTH / SieveShare.SCORES * (SieveShare.BOTH + 1)]++;
                through += score >= (whole ? 0 : share.needed()) && through < most ? 1 : 0;

                if (whole && score == SieveShare.SCORES - 1) {
                    share.addFind(1.0, score, score);
                }
            }

            if (whole) {
                share.addWhole(1000, both);
            }

            share.add(counts, 1000 * SIFTING, through, through * 8.0e-6, whole ? 0 : through, whole ? 0.0 : through * 24.0e-6);
        }

        assertTrue(share.isEasy());
        assertTrue(share.most(1000) < 20, () -> share.most(1000) + " get through");
    }

    /** @param direct how long it takes to look at a seed right after the first sieve */
    private static boolean isDirect(double fineSkill, double direct) {
        SplittableRandom random = new SplittableRandom(9L);
        SieveShare share = new SieveShare(true, 8000.0);

        for (int batch = 0; batch < 400; batch++) {
            boolean whole = share.isNextWhole();
            boolean isDirect = !whole && share.isNextDirect();
            int needed = whole ? 0 : isDirect ? share.neededDirect() : share.needed();
            int neededFine = whole ? 0 : share.neededFine();
            int[] counts = new int[SieveShare.GROUPS];
            int[] both = new int[SieveShare.BOTH * SieveShare.BOTH];
            int through = 0;
            int left = 0;

            for (int i = 0; i < 2000; i++) {
                int score = score(random.nextDouble());
                int fine = score(random.nextDouble());
                counts[score * SieveShare.GROUPS / SieveShare.SCORES]++;
                both[score * SieveShare.BOTH / SieveShare.SCORES * SieveShare.BOTH + fine * SieveShare.BOTH / SieveShare.SCORES]++;
                through += score >= needed ? 1 : 0;
                left += score >= needed && fine >= neededFine ? 1 : 0;
            }

            if (whole) {
                share.addWhole(2000, both);
            }

            for (int i = 0; whole && i < 100; i++) {
                boolean good = i < 4;
                share.addFind(good ? 0.9 : random.nextDouble() * 0.8, score(rank(random, good ? 0.9 : 0.0)), score(rank(random, good ? fineSkill : 0.0)));
            }

            if (isDirect) {
                share.addDirect(counts, 2000 * SIFTING, through, through * direct);
            } else {
                share.add(counts, 2000 * SIFTING, through, through * CHECKING, whole ? 0 : left, whole ? 0.0 : left * LOOKING);
            }
        }

        return share.isDirect();
    }

    @Test
    void leavesOutAFineSieveThatDoesNotHelp() {
        assertTrue(isDirect(0.0, LOOKING * 1.2));
        assertFalse(isDirect(0.97, LOOKING * 5.0));
    }
}
