package io.github.clonnix.terrasketch.core.sketch;

import java.util.ArrayDeque;

/** How fast something counts right now. The average since the start would still contain the time when it was getting ready. */
public final class RecentSpeed {
    private static final double SECONDS = 4.0;
    private final ArrayDeque<Moment> moments = new ArrayDeque<>();

    /** @return how many were added every second lately */
    public long add(long count, double seconds) {
        this.moments.addLast(new Moment(count, seconds));

        // Always keeps one that is at least as old as the time to look back.
        while (this.moments.size() > 2 && seconds - this.moments.stream().skip(1).findFirst().orElseThrow().seconds >= SECONDS) {
            this.moments.removeFirst();
        }

        Moment first = this.moments.getFirst();

        if (this.moments.size() == 1) {
            first = new Moment(0L, 0.0);
        }

        return Math.round((count - first.count) / Math.max(0.1, seconds - first.seconds));
    }

    private record Moment(long count, double seconds) {
    }
}
