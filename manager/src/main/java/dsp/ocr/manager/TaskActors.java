package dsp.ocr.manager;

import dsp.ocr.common.Log;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * The pool of threads keyed by the task ID (0022, design D4): the approach of the {@code ActorThreadPool} of the Reactor
 * pattern, with the task ID as the actor. The work of one task runs in sequence, in the order it was handed over; the
 * work of different tasks runs in parallel.
 *
 * <p>How the sequence is kept: a map from a task ID to its queue of jobs, and a set of the tasks that have a run in the
 * pool, both changed only under one lock. {@link #submit} adds the job to the end of its task's queue, and gives the pool
 * one run of the task only if the task has none. A run executes the first job of the queue, and then, under the lock,
 * either gives the pool the next run of the same task or, if the queue is empty, removes the task from both. So a task
 * has at most one run at any moment and its jobs leave the queue in the order they were added. The lock taken between two
 * jobs also makes everything the first wrote visible to the second, so the state of a task needs no lock of its own. The
 * next run goes to the end of the pool's queue, so the jobs of other tasks run in between and one task cannot hold a
 * thread for ever.
 */
final class TaskActors implements AutoCloseable {
    /** The largest pool (0022): the work waits on the network, not the CPU, and an instance has 2 vCPUs. */
    static final int MAX_THREADS = 4;

    private final Object lock = new Object();
    private final Map<UUID, ArrayDeque<Runnable>> queues = new HashMap<>();
    private final Set<UUID> hasRun = new HashSet<>();
    private final ScheduledThreadPoolExecutor pool;
    private final Log log;
    private final Consumer<Throwable> onFailure;
    private volatile boolean closed;

    /** The size of the pool: manager-clients-n, and at most 4 (0022). */
    static int threadsFor(int managerClientsN) {
        return Math.min(managerClientsN, MAX_THREADS);
    }

    /** {@code onFailure} sees every throwable that a job throws: the manager decides there if it is a failure that will not change. */
    TaskActors(int threads, Log log, Consumer<Throwable> onFailure) {
        AtomicInteger number = new AtomicInteger();
        this.pool = new ScheduledThreadPoolExecutor(threads, runnable -> {
            Thread thread = new Thread(runnable, "task-actor-" + number.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        this.log = log;
        this.onFailure = onFailure;
    }

    /** Hands the job over: it runs after every job already handed over for the same task, and never at the same time. */
    void submit(UUID taskId, Runnable job) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            queues.computeIfAbsent(taskId, id -> new ArrayDeque<>()).add(job);
            if (hasRun.add(taskId)) {
                startRun(taskId);
            }
        }
    }

    /** Hands the job over after the delay (for example, the next try of a step that failed, 0022). */
    void submitLater(UUID taskId, Runnable job, Duration delay) {
        try {
            pool.schedule(() -> submit(taskId, job), delay.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException closedPool) {
            // The manager is ending: nothing is started any more.
        }
    }

    /** How many tasks have a job queued or running: for tests and for the end of the manager. */
    int activeTasks() {
        synchronized (lock) {
            return hasRun.size();
        }
    }

    /** Called under the lock. */
    private void startRun(UUID taskId) {
        try {
            pool.execute(() -> run(taskId));
        } catch (RejectedExecutionException closedPool) {
            queues.remove(taskId);
            hasRun.remove(taskId);
        }
    }

    private void run(UUID taskId) {
        Runnable job;
        synchronized (lock) {
            job = queues.get(taskId).poll();
        }
        try {
            // A throwable must never escape: the pool would keep it in a Future that nobody reads.
            job.run();
        } catch (Throwable t) {
            try {
                log.error("a job of task " + taskId + " failed", t);
                onFailure.accept(t);
            } catch (Throwable inHandler) {
                log.error("the handler of a failed job of task " + taskId + " failed too", inHandler);
            }
        } finally {
            // Always: if this were skipped the task would stay in the set and never get another run.
            synchronized (lock) {
                ArrayDeque<Runnable> queue = queues.get(taskId);
                if (queue != null && !queue.isEmpty()) {
                    startRun(taskId);
                } else {
                    queues.remove(taskId);
                    hasRun.remove(taskId);
                }
            }
        }
    }

    /** Stops the pool: a job in progress is interrupted, and the jobs queued are dropped. Waits up to 5 seconds. */
    @Override
    public void close() {
        synchronized (lock) {
            closed = true;
        }
        pool.shutdownNow();
        try {
            pool.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
