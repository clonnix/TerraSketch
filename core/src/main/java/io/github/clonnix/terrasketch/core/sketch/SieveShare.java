package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/**
 * Decides how many seeds get through the two sieves of a graphics card. The first one sees every seed, and the finer one only
 * what is left. Strict sieves save a lot of time, but also lose good seeds, and how many depends on the terrain and the
 * drawing. So some batches go through both of them whole. Where the good seeds of those had ended up tells what every
 * strictness would find in the same time.
 */
public final class SieveShare {
    /** Scores of the sieves go from 0 to {@link #SCORES}. Those of the first one are counted in this many groups. */
    public static final int GROUPS = 1024;
    public static final int SCORES = 65536;
    /** The scores of both are also counted together, in so many groups for each. */
    public static final int BOTH = 128;
    private static final int GROUP = SCORES / GROUPS;
    private static final int LARGE_GROUP = SCORES / BOTH;

    /** What to do until enough is known. */
    private static final double FIRST = 0.12;
    private static final double FIRST_FINE = 0.04;
    private static final double SMALLEST = 0.03;
    private static final double LARGEST = 0.7;
    private static final double STEP = 1.15;
    /** The best one out of this many seeds counts as good. The search asks for a lot less in the beginning. */
    private static final int SELECTION = 500;
    /**
     * Being stricter finds fewer good seeds out of more. Around the best strictness that hardly makes a difference, and nobody
     * knows it exactly. So everything that is worth at least this part of the best one is fine, and the fastest of those wins.
     */
    private static final double NEARLY = 0.9;
    /**
     * A million seeds in a second is the goal, so a seed may take this long. When that is possible, it may cost a bit more of
     * what is found. The card also needs some time between two batches.
     */
    private static final double GOAL = 0.88e-6;
    private static final double NEARLY_FOR_GOAL = 0.75;
    /**
     * Some drawings are so easy that a lot more seeds than that have a perfect score. None of those is better than another one,
     * and comparing them takes the processor a lot longer than finding them. So then it is enough to find as many as it can
     * compare, and the rest of the time goes to new seeds.
     */
    private static final double PERFECT = 0.995;
    private static final double SMALLEST_EASY = 0.002;
    private static final int FEWEST_FINDS = 20;
    private static final int ENOUGH_FINDS = 100;
    private static final int MOST_FINDS = 400;
    /** What older batches are still worth after a new one. */
    private static final double MEMORY = 0.98;
    private static final double MEMORY_OF_TIME = 0.8;
    /** How much slower a sieve may get with every batch. */
    private static final double SLOWER = 1.01;
    /** One in this many batches goes the way that was worse before. */
    private static final int OTHER = 32;
    /** One in this many batches goes through whole until it is known how long those take. */
    private static final int OFTEN = 8;
    /** After that they get this part of the time, and less as soon as enough is known. */
    private static final double LEARNING = 0.1;
    private static final double LEARNING_MORE = 0.01;
    private static final int FEWEST_BETWEEN = 3;
    private static final int MOST_BETWEEN = 512;
    /** Choosing is some work, and hardly changes from one batch to the next. */
    private static final int CHOOSE_EVERY = 8;

    private final boolean hasFine;
    /** How many perfect seeds the processor can compare in a second. */
    private final double enough;
    private boolean easy;
    private int fineNeeded;
    private long perfectSeeds;
    private final double[] counts = new double[GROUPS];
    /** One row for each group of the first sieve. Only from batches that went through whole. */
    private final double[] both = new double[BOTH * BOTH];
    private double bothSeeds;
    /** The best seeds of all batches that went through whole. */
    private final TreeSet<Find> finds = new TreeSet<>(Comparator.comparingDouble(Find::score).reversed().thenComparingInt(Find::number));
    private long wholeSeeds;
    private int findCount;
    private double siftedSeeds;
    /**
     * What the first sieve costs for a seed. The time hardly depends on the seed, but a card can take a while to start when it
     * did not run for a moment. So this is the best time lately.
     */
    private double siftCost = Double.POSITIVE_INFINITY;
    private double checkedSeeds;
    private double checkedTime;
    private double lookedSeeds;
    private double lookedTime;
    private double share = FIRST;
    private double fineShare = FIRST_FINE;
    private double kept = 1.0;
    private boolean known;
    /** What it is worth to use both sieves, and to look right after the first one. Both have their own strictness. */
    private double value;
    private double directValue;
    /** How long both of them take for a seed. */
    private double cost;
    private double directCost;
    private double directSeeds;
    private double directTime;
    private double directShare = FIRST_FINE;
    private double directKept = 1.0;
    private boolean directEasy;
    private int untilOther = 3;
    /** How long usual batches and whole ones take, or zero. */
    private double usualTime;
    private double wholeTime;
    private int untilWhole;
    private int added;

    /**
     * @param hasFine whether there is a second sieve
     * @param enough  how many finds can be compared in a second
     */
    public SieveShare(boolean hasFine, double enough) {
        this.hasFine = hasFine;
        this.enough = enough;
    }

    /** Whether the next batch should go through whole, to learn from it. */
    public boolean isNextWhole() {
        if (this.siftedSeeds != 0.0 && this.untilWhole-- > 0) {
            return false;
        }

        double part = this.goodFinds() < ENOUGH_FINDS ? LEARNING : LEARNING_MORE;
        this.untilWhole = this.usualTime <= 0.0 || this.wholeTime <= 0.0 ? OFTEN - 1
                : (int) Math.clamp(this.wholeTime / this.usualTime * (1.0 - part) / part, FEWEST_BETWEEN, MOST_BETWEEN);
        return true;
    }

    /** @param seconds how long the card was busy with a batch */
    public void addTime(double seconds, boolean isWhole) {
        if (isWhole) {
            this.wholeTime = this.wholeTime == 0.0 ? seconds : this.wholeTime * MEMORY_OF_TIME + seconds * (1.0 - MEMORY_OF_TIME);
        } else {
            this.usualTime = this.usualTime == 0.0 ? seconds : this.usualTime * MEMORY_OF_TIME + seconds * (1.0 - MEMORY_OF_TIME);
        }
    }

    /**
     * @param scores   how many seeds have a score of each group in the first sieve
     * @param sifting  how long that took, in seconds
     * @param checked  how many seeds went on to the second one, or to the look when there is only one
     * @param checking how long the second one took, or zero
     * @param looked   how many seeds were looked at after that
     * @param looking  how long that took
     */
    public void add(int[] scores, double sifting, int checked, double checking, int looked, double looking) {
        double seeds = 0.0;

        for (int i = 0; i < GROUPS; i++) {
            this.counts[i] = this.counts[i] * MEMORY + scores[i];
            seeds += scores[i];
        }

        this.siftedSeeds = this.siftedSeeds * MEMORY + seeds;
        this.siftCost = Math.min(this.siftCost * SLOWER, sifting / Math.max(1.0, seeds));
        this.checkedSeeds = this.checkedSeeds * MEMORY + checked;
        this.checkedTime = this.checkedTime * MEMORY + checking;
        this.lookedSeeds = this.lookedSeeds * MEMORY + looked;
        this.lookedTime = this.lookedTime * MEMORY + looking;

        if (!this.known || this.added++ % CHOOSE_EVERY == 0) {
            this.choose();
        }
    }

    /** The same for a batch that did not go through the second sieve. */
    public void addDirect(int[] scores, double sifting, int looked, double looking) {
        this.directSeeds = this.directSeeds * MEMORY_OF_TIME + looked;
        this.directTime = this.directTime * MEMORY_OF_TIME + looking;
        this.add(scores, sifting, 0, 0.0, 0, 0.0);
    }

    /** Whether looking right after the first sieve is better, because the second one hardly helps with this drawing. */
    public boolean isDirect() {
        if (!this.known) {
            return false;
        }

        double nearly = this.directCost <= GOAL != this.cost <= GOAL ? NEARLY_FOR_GOAL : NEARLY;
        boolean isClose = Math.min(this.directValue, this.value) >= Math.max(this.directValue, this.value) * nearly;
        return isClose ? this.directCost < this.cost : this.directValue > this.value;
    }

    /** Whether the next batch should do that. The other way gets a try once in a while. */
    public boolean isNextDirect() {
        if (!this.hasFine) {
            return false;
        }

        if (--this.untilOther > 0) {
            return this.isDirect();
        }

        this.untilOther = OTHER;
        return !this.isDirect();
    }

    /** The lowest score of the first sieve that gets through when there is no second one. */
    public int neededDirect() {
        return this.directShare < 1.0 ? this.scoreOf(this.directShare) : 0;
    }

    public double directShare() {
        return this.directShare;
    }

    /** See {@link #most}. */
    public int mostDirect(int seeds) {
        return this.directEasy ? Math.max(1, (int) Math.ceil(this.directShare * seeds)) : Integer.MAX_VALUE;
    }

    /**
     * Has to be told about batches that went through whole, before their finds.
     *
     * @param scores how many seeds have which scores in both sieves, one row for each group of the first one
     */
    public void addWhole(int seeds, int[] scores) {
        this.wholeSeeds += seeds;

        for (int i = 0; this.hasFine && i < this.both.length; i++) {
            this.both[i] += scores[i];
            this.bothSeeds += scores[i];
        }
    }

    /**
     * @param score how good the seed really is, from 0 to 1
     * @param sieve the score that the first sieve gave it
     * @param fine  the score of the second one
     */
    public void addFind(double score, int sieve, int fine) {
        this.finds.add(new Find(score, sieve, fine, this.findCount++));
        this.perfectSeeds += score >= PERFECT ? 1 : 0;

        if (this.finds.size() > MOST_FINDS) {
            this.finds.pollLast();
        }
    }

    private record Find(double score, int sieve, int fine, int number) {
    }

    private int goodFinds() {
        return (int) Math.min(this.finds.size(), this.wholeSeeds / SELECTION);
    }

    private void choose() {
        int good = this.goodFinds();

        if (good < FEWEST_FINDS || this.lookedSeeds <= 0.0 || this.siftedSeeds <= 0.0) {
            return;
        }

        this.chooseDirect(good);
        double check = this.checkedTime / Math.max(1.0, this.checkedSeeds);
        double look = this.lookedTime / this.lookedSeeds;
        Find[] best = this.finds.stream().limit(good).toArray(Find[]::new);
        this.known = true;
        this.easy = best[good - 1].score >= PERFECT && this.chooseEasy(check, look);

        if (this.easy) {
            return;
        }

        if (this.directEasy) {
            // The second sieve cannot find enough.
            this.value = 0.0;
            return;
        }

        List<Choice> choices = new ArrayList<>();

        // Without the first sieve it takes no time, and lets everything through.
        for (double next = SMALLEST; ; next *= STEP) {
            boolean strict = next <= LARGEST;
            double through = strict ? next : 1.0;
            int needed = strict ? this.scoreOf(next) : 0;
            double time = strict ? this.siftCost : 0.0;
            // How many of the good ones have at least which score in the second sieve.
            int[] left = new int[BOTH + 1];

            for (Find find : best) {
                if (find.sieve >= needed) {
                    left[this.hasFine ? Math.min(BOTH - 1, find.fine / LARGE_GROUP) : 0]++;
                }
            }

            double[] shares = this.sharesAbove(needed, through);
            int found = 0;

            for (int i = BOTH - 1; i >= 0; i--) {
                found += left[i];
                choices.add(new Choice(through, shares[i], (double) found / good, time + through * check + shares[i] * look));
            }

            if (!strict) {
                break;
            }
        }

        Choice choice = fastestOf(choices);
        this.value = choice.worth();
        this.cost = choice.time;
        this.share = choice.share;
        this.fineShare = choice.fine;
        this.kept = choice.kept;
    }

    /**
     * @param share how many seeds get through the first sieve
     * @param fine  how many get through both
     * @param kept  how many of the good ones do
     * @param time  what a seed costs then, in seconds
     */
    private record Choice(double share, double fine, double kept, double time) {
        private double worth() {
            return this.kept / this.time;
        }
    }

    /** The fastest one of those that are nearly the best, or the best one that is fast enough for the goal. */
    private static Choice fastestOf(List<Choice> choices) {
        double most = choices.stream().mapToDouble(Choice::worth).max().orElseThrow();
        Choice fastest = choices.stream().filter(choice -> choice.worth() >= most * NEARLY).min(Comparator.comparingDouble(Choice::time)).orElseThrow();

        if (fastest.time <= GOAL) {
            return fastest;
        }

        return choices.stream().filter(choice -> choice.time <= GOAL && choice.worth() >= most * NEARLY_FOR_GOAL).max(Comparator.comparingDouble(Choice::worth)).orElse(fastest);
    }

    /** How strict the first sieve should be when there is no second one, and what that is worth. */
    private void chooseDirect(int good) {
        this.directValue = 0.0;
        this.directEasy = false;

        if (this.directSeeds <= 0.0) {
            return;
        }

        double look = this.directTime / this.directSeeds;
        Find[] best = this.finds.stream().limit(good).toArray(Find[]::new);
        Find[] perfect = this.finds.stream().filter(find -> find.score >= PERFECT).toArray(Find[]::new);
        double fastest = Double.POSITIVE_INFINITY;

        for (double next = SMALLEST_EASY; next <= LARGEST; next *= STEP) {
            int needed = this.scoreOf(next);

            if (best[good - 1].score >= PERFECT) {
                double above = Math.max(1.0e-9, this.shareAbove(needed));
                double part = Math.min(1.0, next / above);
                double time = this.siftCost + Math.min(next, above) * look;
                double found = (double) Arrays.stream(perfect).filter(find -> find.sieve >= needed).count() / perfect.length * part;

                if (time < fastest && (double) this.perfectSeeds / this.wholeSeeds * found / time >= this.enough) {
                    fastest = time;
                    this.directEasy = true;
                    this.directShare = next;
                    this.directKept = found;
                    // There are enough finds, so only the speed matters.
                    this.directValue = 1.0 / time;
                }
            }
        }

        if (this.directEasy) {
            this.directCost = fastest;
            return;
        }

        List<Choice> choices = new ArrayList<>();

        for (double next = SMALLEST; next <= LARGEST; next *= STEP) {
            int needed = this.scoreOf(next);
            double found = (double) Arrays.stream(best).filter(find -> find.sieve >= needed).count() / good;
            choices.add(new Choice(next, next, found, this.siftCost + next * look));
        }

        Choice choice = fastestOf(choices);
        this.directValue = choice.worth();
        this.directCost = choice.time;
        this.directShare = choice.share;
        this.directKept = choice.kept;
    }

    /**
     * The fastest way that still finds enough perfect seeds. Many seeds have the same score in the sieves then, so only some
     * of those get through.
     *
     * @return whether there is one
     */
    private boolean chooseEasy(double check, double look) {
        Find[] perfect = this.finds.stream().filter(find -> find.score >= PERFECT).toArray(Find[]::new);
        double perfectShare = (double) this.perfectSeeds / this.wholeSeeds;
        double fastest = Double.POSITIVE_INFINITY;

        for (double next = SMALLEST_EASY; next <= LARGEST; next *= STEP) {
            int needed = this.scoreOf(next);
            double above = this.shareAbove(needed);
            double part = Math.min(1.0, next / Math.max(1.0e-9, above));
            double[] shares = this.sharesAbove(needed, Math.max(next, above));
            int[] left = new int[BOTH + 1];

            for (Find find : perfect) {
                if (find.sieve >= needed) {
                    left[this.hasFine ? Math.min(BOTH - 1, find.fine / LARGE_GROUP) : 0]++;
                }
            }

            int found = 0;

            for (int i = BOTH - 1; i >= 0; i--) {
                found += left[i];
                double time = this.siftCost + Math.min(next, above) * check + shares[i] * part * look;
                double hits = perfectShare * found / perfect.length * part;

                if (time < fastest && hits / time >= this.enough) {
                    fastest = time;
                    this.value = 1.0 / time;
                    this.cost = time;
                    this.share = next;
                    this.fineShare = shares[i] * part;
                    this.kept = (double) found / perfect.length * part;
                    this.fineNeeded = i * LARGE_GROUP;
                }
            }
        }

        return fastest < Double.POSITIVE_INFINITY;
    }

    /** How many seeds have at least this score in the first sieve, from 0 to 1. */
    private double shareAbove(int score) {
        double above = 0.0;

        for (int i = score / GROUP; i < GROUPS; i++) {
            above += this.counts[i];
        }

        return above / this.siftedSeeds;
    }

    /** The most seeds of a batch that go on after the first sieve. Many have the same score when the drawing is easy. */
    public int most(int seeds) {
        return this.easy ? Math.max(1, (int) Math.ceil(this.share * seeds)) : Integer.MAX_VALUE;
    }

    /** Whether so many seeds are perfect that only a few of them are needed. */
    public boolean isEasy() {
        return this.isDirect() ? this.directEasy : this.easy;
    }

    /** Which part of all seeds has at least which score in the second sieve, out of those that get through the first one. */
    private double[] sharesAbove(int needed, double through) {
        double[] shares = new double[BOTH + 1];

        if (!this.hasFine || this.bothSeeds <= 0.0) {
            Arrays.fill(shares, through);
            return shares;
        }

        for (int row = needed / LARGE_GROUP; row < BOTH; row++) {
            // The first row is only a part of a group.
            double part = row == needed / LARGE_GROUP ? 1.0 - (double) (needed % LARGE_GROUP) / LARGE_GROUP : 1.0;

            for (int i = 0; i < BOTH; i++) {
                shares[i] += this.both[row * BOTH + i] * part;
            }
        }

        for (int i = BOTH - 1; i >= 0; i--) {
            shares[i] += shares[i + 1];
        }

        double all = shares[0];

        for (int i = 0; i < BOTH; i++) {
            shares[i] = all <= 0.0 ? through : shares[i] / all * through;
        }

        return shares;
    }

    /** The lowest score of the first sieve that gets through. */
    public int needed() {
        return this.helps() ? this.scoreOf(this.share) : 0;
    }

    private int scoreOf(double share) {
        double above = 0.0;

        for (int i = GROUPS - 1; i > 0; i--) {
            above += this.counts[i];

            if (above > share * this.siftedSeeds) {
                // A group with too many seeds stays out, unless nothing would be left.
                return Math.min(GROUPS - 1, above - this.counts[i] > 0.0 ? i + 1 : i) * GROUP;
            }
        }

        return 0;
    }

    /** The same for the second one. */
    public int neededFine() {
        if (!this.hasFine || this.bothSeeds <= 0.0) {
            return 0;
        }

        if (this.easy) {
            return this.fineNeeded;
        }

        double[] shares = this.sharesAbove(this.needed(), this.share);
        // Groups are large, so the score is between two of them.
        double wanted = this.fineShare * (1.0 + 1.0e-9);

        for (int i = BOTH - 1; i >= 0; i--) {
            if (shares[i] > wanted) {
                double part = (shares[i] - wanted) / (shares[i] - shares[i + 1]);
                return (int) ((i + part) * LARGE_GROUP);
            }
        }

        return 0;
    }

    /** Whether the first sieve finds more than going without it. */
    public boolean helps() {
        return this.share < 1.0;
    }

    /** How many seeds get through the first one, from 0 to 1. */
    public double share() {
        return this.share;
    }

    /** How many get through both. */
    public double fineShare() {
        return this.hasFine ? Math.min(this.share, this.fineShare) : this.share;
    }

    /** Whether it has seen enough good seeds to know what it does. */
    public boolean isKnown() {
        return this.known;
    }

    /** How many of the good seeds get through, as soon as it is known. */
    public double kept() {
        return this.isDirect() ? this.directKept : this.kept;
    }
}
