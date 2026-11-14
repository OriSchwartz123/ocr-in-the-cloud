package dsp.ocr.manager;

import dsp.ocr.common.Log;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * One thread that runs one round every interval, and also when asked ({@link #runNow}): the manager's heartbeat (0002) and
 * its scaling (0003) are each one of these. One thread, so two rounds never overlap, whatever the number of requests: two
 * computations of the scaling can never launch for the same free slot.
 *
 * <p>A round catches every exception and error, and logs it, because an exception that leaves the task of a
 * {@code ScheduledExecutorService} cancels every later round, silently (0021). A failure that will not change (expired
 * credentials, a missing permission) also stops the manager (0022); anything else is tried again at the next round.
 */
final class PeriodicTask implements AutoCloseable {
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(5);

    private final String name;
    private final Duration interval;
    private final Runnable round;
    private final String callName;
    private final Log log;
    private final ManagerStop stop;
    private final ScheduledExecutorService executor;

    /** {@code callName} names the calls of the round in the message of a stop, for example "EC2". */
    PeriodicTask(String name, Duration interval, Runnable round, String callName, Log log, ManagerStop stop) {
        this.name = name;
        this.interval = interval;
        this.round = round;
        this.callName = callName;
        this.log = log;
        this.stop = stop;
        this.executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "periodic-" + name);
            thread.setDaemon(true);
            return thread;
        });
    }

    /** The first round is one interval from now: the caller has just done what the first round would do. */
    void start() {
        executor.scheduleWithFixedDelay(this::safeRound, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Asks for a round at once, in the thread of the task, after the round that runs now. A closed task ignores it. */
    void runNow() {
        try {
            executor.execute(this::safeRound);
        } catch (RejectedExecutionException closed) {
            // the manager is ending
        }
    }

    private void safeRound() {
        try {
            round.run();
        } catch (Throwable e) {
            if (stop.stopIfWillNotChange(e, callName)) {
                log.error("stopping: " + stop.reason() + " (" + name + " failed)");
                return;
            }
            log.error(name + ": a round failed, the next round is in " + interval.toSeconds() + " seconds or at the next request", e);
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(CLOSE_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn(name + ": the thread did not end in " + CLOSE_WAIT.toSeconds() + " seconds");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
