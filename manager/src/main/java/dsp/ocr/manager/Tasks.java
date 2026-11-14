package dsp.ocr.manager;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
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
