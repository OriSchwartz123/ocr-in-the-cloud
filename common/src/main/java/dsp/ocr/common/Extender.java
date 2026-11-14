package dsp.ocr.common;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * The one scheduler thread that extends the visibility timeout of the messages in process (0007, 0021, 0022), moved here
 * from the worker so that the manager extends its task messages with the same code. Every round sets the timeout of each
 * registered message to {@code timeoutSeconds}. A message that has been registered for longer than the limit, if there is
 * one, is dropped, and returns to the queue by its own timeout. The worker has a limit of 5 minutes; the manager has none.
 *
 * <p>The registry is a {@link ConcurrentHashMap} because the processing threads register and remove while the scheduler
 * iterates. Each entry has its own lock, so {@link #remove} returns only when no extension of that message is running
 * and none will start, and one slow extension does not delay the removal of another message.
 */
public final class Extender implements AutoCloseable {
    private static final class Entry {
        final String queueUrl;
        final String receiptHandle;
        final String description;
        final long startNanos;
        boolean stopped; // guarded by the entry's own lock

        Entry(String queueUrl, String receiptHandle, String description, long startNanos) {
            this.queueUrl = queueUrl;
            this.receiptHandle = receiptHandle;
            this.description = description;
            this.startNanos = startNanos;
        }
    }

    private final Queues queues;
    private final FailureStop stop;
    private final Log log;
    private final int timeoutSeconds;
    private final Duration limit; // null: no limit
    private final LongSupplier nanos;
    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler;

    /** The times are parameters: the product passes the constants of 0007 and 0021, the tests pass milliseconds. */
    public Extender(Queues queues, FailureStop stop, Log log, Duration interval, int timeoutSeconds, Duration limit) {
        this(queues, stop, log, interval, timeoutSeconds, limit, System::nanoTime);
    }

    /** An extender with no limit on how long a message is extended, for the manager's task messages (0022). */
    public static Extender withoutLimit(Queues queues, FailureStop stop, Log log, Duration interval, int timeoutSeconds) {
        return new Extender(queues, stop, log, interval, timeoutSeconds, null, System::nanoTime);
    }

    Extender(Queues queues, FailureStop stop, Log log, Duration interval, int timeoutSeconds, Duration limit,
             LongSupplier nanos) {
        this.queues = queues;
        this.stop = stop;
        this.log = log;
        this.timeoutSeconds = timeoutSeconds;
        this.limit = limit;
        this.nanos = nanos;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "extender");
            thread.setDaemon(true);
            return thread;
        });
        // scheduleWithFixedDelay, not AtFixedRate: after a slow round the next one waits a full interval, so no bunching.
        scheduler.scheduleWithFixedDelay(this::round, interval.toMillis(), interval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Starts extending the message. The description goes into every log line about it. */
    public void register(String queueUrl, String receiptHandle, String description) {
        entries.put(receiptHandle, new Entry(queueUrl, receiptHandle, description, nanos.getAsLong()));
    }

    /**
     * Stops extending the message. Returns only when no extension of it is in progress, and none will follow. Does
     * nothing for a handle that is not registered (already removed, or dropped by the limit).
     */
    public void remove(String receiptHandle) {
        Entry entry = entries.get(receiptHandle);
        if (entry == null) {
            return;
        }
        synchronized (entry) {
            entry.stopped = true;
            entries.remove(receiptHandle);
        }
    }

    /** One round. It catches everything: an exception that escapes would cancel every later round, silently. */
    private void round() {
        try {
            for (Entry entry : entries.values()) {
                extend(entry);
            }
        } catch (Throwable t) {
            log.error("a round of visibility extensions failed; the next round goes on", t);
        }
    }

    private void extend(Entry entry) {
        try {
            synchronized (entry) {
                if (entry.stopped) {
                    return;
                }
                if (limit != null && nanos.getAsLong() - entry.startNanos > limit.toNanos()) {
                    entry.stopped = true;
                    entries.remove(entry.receiptHandle);
                    log.error("processing has taken longer than " + limit.toSeconds() + " seconds; the message is not extended any more "
                            + "and returns to the queue by its visibility timeout (" + entry.description + ")");
                    return;
                }
                try {
                    queues.setVisibility(entry.queueUrl, entry.receiptHandle, timeoutSeconds);
                } catch (Throwable e) {
                    classifyFailure(entry, e);
                }
            }
        } catch (Throwable t) {
            log.error("extending a message failed unexpectedly (" + entry.description + ")", t);
        }
    }

    private void classifyFailure(Entry entry, Throwable e) {
        if (AwsErrors.isReceiptHandleCallError(e)) {
            // The message was deleted or released between the round and the call: an expected race (0021).
            log.warn("the message was already deleted, released or received again, so it is not extended ("
                    + entry.description + "): " + e.getClass().getSimpleName());
            entry.stopped = true;
            entries.remove(entry.receiptHandle);
        } else if (stop.stopIfWillNotChange(e)) {
            log.error("an extension failed with a failure that will not change: " + stop.reason() + " (" + entry.description + ")");
        } else {
            log.warn("an extension failed; it is tried again in the next round (" + entry.description + "): " + e);
        }
    }

    /** Stops the scheduler thread and waits for a round in progress, up to 5 seconds. */
    @Override
    public void close() {
        scheduler.shutdownNow();
        try {
            scheduler.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
