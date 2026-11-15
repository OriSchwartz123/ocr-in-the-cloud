package dsp.ocr.common;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * One thread that runs one round every interval, and also when asked ({@link #runNow}): the manager's heartbeat (0002) and
 * its scaling (0003), and the worker's watch (0008), are each one of these. One thread, so two rounds never overlap, whatever the number of requests: two
 * computations of the scaling can never launch for the same free slot.
 *
 * <p>A round catches every exception and error, and logs it, because an exception that leaves the task of a
 * {@code ScheduledExecutorService} cancels every later round, silently (0021). A failure that will not change (expired
 * credentials, a missing permission) also stops the component (0021, 0022); anything else is tried again at the next round.
 */
public final class PeriodicTask implements AutoCloseable {
    private static final Duration CLOSE_WAIT = Duration.ofSeconds(5);

    private final String name;
    private final Duration interval;
    private final Runnable round;
    private final String callName;
    private final Log log;
    private final FailureStop stop;
    private final ScheduledExecutorService executor;
    /** Set by {@link #close} before it interrupts: a round that fails after that was cut short, it did not fail by itself. */
    private volatile boolean closing;

    /** {@code callName} names the calls of the round in the message of a stop, for example "EC2". */
    public PeriodicTask(String name, Duration interval, Runnable round, String callName, Log log, FailureStop stop) {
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
    public void start() {
        executor.scheduleWithFixedDelay(this::safeRound, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Asks for a round at once, in the thread of the task, after the round that runs now. A closed task ignores it. */
    public void runNow() {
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
            if (closing) {
                // close() interrupts a round that is running, and an SDK call that it aborts throws: the manager is ending, so this
                // is no failure and no stack trace in the log (found in E4 of scaling-and-lifecycle).
                log.info(name + ": a round was cut short by the shutdown (" + e.getClass().getSimpleName() + ")");
                return;
            }
            if (stop.stopIfWillNotChange(e)) {
                log.error("stopping: " + stop.reason() + " (" + name + " failed, a call to " + callName + ")");
                return;
            }
            log.error(name + ": a round failed, the next round is in " + interval.toSeconds() + " seconds or at the next request", e);
        }
    }

    @Override
    public void close() {
        closing = true;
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
