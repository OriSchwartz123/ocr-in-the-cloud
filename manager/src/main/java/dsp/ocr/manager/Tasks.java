package dsp.ocr.manager;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;

/**
 * The active tasks by task ID, and the free capacity of the manager (design D5, 0001, 0004): a place for each of the
 * manager-clients-n tasks it may have. The input thread takes a place before every receive, so a full manager makes no
 * receive at all, and a task keeps its place until its message is deleted or it is given up. The map is concurrent
 * because the jobs of different tasks add and remove entries at the same time.
 */
final class Tasks {
    private final ConcurrentHashMap<UUID, Task> active = new ConcurrentHashMap<>();
    private final Semaphore places;
    private final int capacity;
    private final IntConsumer onChange;
    private final AtomicInteger polling = new AtomicInteger();
    private volatile boolean holdingFinishes;

    Tasks(int capacity) {
        this(capacity, count -> { });
    }

    /**
     * {@code onChange} hears the number of active tasks after every {@link #add} and every {@link #end} that ended a task
     * (ec2-deployment: the manager writes it in its tag, 0002). It runs in the thread of the caller, outside any lock of
     * this class, and must not throw.
     */
    Tasks(int capacity, IntConsumer onChange) {
        this.capacity = capacity;
        this.places = new Semaphore(capacity);
        this.onChange = onChange;
    }

    /** Waits for a free place and takes it. The caller gives it back with {@link #releasePlace} or {@link #end}. */
    void acquirePlace() throws InterruptedException {
        places.acquire();
    }

    void releasePlace() {
        places.release();
    }

    void add(Task task) {
        active.put(task.id, task);
        onChange.accept(active.size());
    }

    /** The active task, or null. */
    Task get(UUID taskId) {
        return active.get(taskId);
    }

    /**
     * Removes the task and gives its place back, once: a second call for the same task does nothing, so a place can
     * never be given back twice. Returns whether the task was active.
     */
    boolean end(UUID taskId) {
        if (active.remove(taskId) == null) {
            return false;
        }
        places.release();
        onChange.accept(active.size());
        return true;
    }

    int size() {
        return active.size();
    }

    /** The active tasks now (a copy), for the shutdown to release their finishes. */
    List<Task> activeTasks() {
        return List.copyOf(active.values());
    }

    // ---- The shutdown (scaling-and-lifecycle, 0008)

    /**
     * From now on a task whose results are complete does not write its summary file or send its done message: it waits for
     * the shutdown to terminate the workers first (the order of the assignment, p. 2). Tasks that finished before this call
     * are not affected.
     */
    void holdFinishes() {
        holdingFinishes = true;
    }

    boolean holdingFinishes() {
        return holdingFinishes;
    }

    /** The input thread holds a place while it waits in a long poll: that place belongs to no task. */
    void pollStarted() {
        polling.incrementAndGet();
    }

    void pollEnded() {
        polling.decrementAndGet();
    }

    /**
     * True when every active task has all its results (and so waits for its finish to be released), and no place is held
     * by a task that is not in the map yet: one that was received and whose start job has not run. A place held by the
     * input thread's long poll is not such a task.
     */
    boolean allResultsComplete() {
        int heldByTasks = capacity - places.availablePermits() - polling.get();
        if (heldByTasks != active.size()) {
            return false;
        }
        for (Task task : active.values()) {
            if (!task.resultsComplete) {
                return false;
            }
        }
        return true;
    }

    /**
     * True when no task is left: none in the map, and no place held by one that was received and has not started. The
     * place of the input thread's long poll is not a task.
     */
    boolean noTasksLeft() {
        return capacity - places.availablePermits() - polling.get() == 0 && active.isEmpty();
    }

    /** Waits until {@link #noTasksLeft}; false if the time passes first. */
    boolean awaitNoTasks(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (!noTasksLeft()) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            Thread.sleep(10);
        }
        return true;
    }

    /** Waits until {@link #allResultsComplete}; false if the time passes first. */
    boolean awaitAllResultsComplete(long timeout, TimeUnit unit) throws InterruptedException {
        long deadline = System.nanoTime() + unit.toNanos(timeout);
        while (!allResultsComplete()) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            Thread.sleep(10);
        }
        return true;
    }

    /**
     * Waits until every place is free, which means that every task the manager received has ended, including a task
     * that was received but is not yet in the map. Returns false if the time passes first.
     */
    boolean awaitAllPlacesFree(long timeout, TimeUnit unit) throws InterruptedException {
        if (places.tryAcquire(capacity, timeout, unit)) {
            places.release(capacity);
            return true;
        }
        return false;
    }
}
