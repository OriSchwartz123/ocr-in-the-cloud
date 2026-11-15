package dsp.ocr.manager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Since when the manager has had no active task (0008, "No clients"): from its startup, or from the moment its last task
 * ended. It is told the number of active tasks at every change, so the time is exact, not the time of a round of the
 * heartbeat thread, which could be up to 30 seconds late. The clock is the manager's own, the one of its heartbeat.
 */
final class IdleTracker {
    private final Clock clock;
    private volatile Instant idleSince;

    IdleTracker(Clock clock) {
        this.clock = clock;
        this.idleSince = clock.instant();
    }

    /** The number of active tasks after a change: 0 starts the count, anything above 0 ends it. */
    void tasksChanged(int count) {
        idleSince = count == 0 ? clock.instant() : null;
    }

    /** True if there has been no active task for at least {@code time} without a break. */
    boolean idleFor(Duration time) {
        Instant since = idleSince;
        return since != null && !clock.instant().isBefore(since.plus(time));
    }

    /** For the log: how long the manager has been idle, or null if it has a task. */
    Duration idleTime() {
        Instant since = idleSince;
        return since == null ? null : Duration.between(since, clock.instant());
    }
}
