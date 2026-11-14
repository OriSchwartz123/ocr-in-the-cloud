package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

/** The active tasks and the free capacity (manager-core, task 4.5; design D5). */
class TasksTest {
    private static Task task() {
        return new Task(UUID.randomUUID(), "https://queue", "handle");
    }

    // ---- ec2-deployment, task 4.3 (0002): the listener hears every change of the number of active tasks

    @Test
    void theListenerHearsTheNumberOfActiveTasksAfterEveryAddAndEnd() {
        java.util.List<Integer> heard = new java.util.concurrent.CopyOnWriteArrayList<>();
        Tasks tasks = new Tasks(3, heard::add);
        Task first = task();
        Task second = task();
        tasks.add(first);
        tasks.add(second);
        tasks.end(first.id);
        tasks.end(second.id);
        assertEquals(java.util.List.of(1, 2, 1, 0), heard);
    }

    @Test
    void aSecondEndOfTheSameTaskIsNotHeard() {
        java.util.List<Integer> heard = new java.util.concurrent.CopyOnWriteArrayList<>();
        Tasks tasks = new Tasks(1, heard::add);
        Task task = task();
        tasks.add(task);
        tasks.end(task.id);
        tasks.end(task.id);
        assertEquals(java.util.List.of(1, 0), heard);
    }

    @Test
    void aTaskThatIsGivenAPlaceButNeverAddedIsNotHeard() throws Exception {
        java.util.List<Integer> heard = new java.util.concurrent.CopyOnWriteArrayList<>();
        Tasks tasks = new Tasks(1, heard::add);
        tasks.acquirePlace();
        tasks.releasePlace();
        assertEquals(java.util.List.of(), heard);
    }

    @Test
    void aTaskThatWasAddedIsFoundByItsId() {
        Tasks tasks = new Tasks(2);
        Task task = task();
        tasks.add(task);

        assertSame(task, tasks.get(task.id));
        assertNull(tasks.get(UUID.randomUUID()));
        assertEquals(1, tasks.size());
    }

    @Test
    void withTwoPlacesTheThirdAcquireWaitsUntilAPlaceIsGivenBack() throws Exception {
        Tasks tasks = new Tasks(2);
        tasks.acquirePlace();
        tasks.acquirePlace();
        CountDownLatch acquired = new CountDownLatch(1);
        Thread third = new Thread(() -> {
            try {
                tasks.acquirePlace();
                acquired.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        third.start();

        assertFalse(acquired.await(150, TimeUnit.MILLISECONDS), "the manager is full");
        tasks.releasePlace();
        assertTrue(acquired.await(10, TimeUnit.SECONDS));
    }

    @Test
    void endingATaskGivesItsPlaceBackOnceOnly() throws Exception {
        Tasks tasks = new Tasks(1);
        tasks.acquirePlace();
        Task task = task();
        tasks.add(task);

        assertTrue(tasks.end(task.id));
        assertFalse(tasks.end(task.id), "a second end of the same task changes nothing");
        tasks.acquirePlace(); // the one place is free again
        AtomicBoolean second = new AtomicBoolean();
        Thread other = new Thread(() -> {
            try {
                tasks.acquirePlace();
                second.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        other.setDaemon(true);
        other.start();
        Thread.sleep(150);
        assertFalse(second.get(), "a place was not given back twice");
        other.interrupt();
    }

    @Test
    void allPlacesAreFreeOnlyWhenEveryReceivedTaskHasEndedEvenOneThatIsNotInTheMapYet() throws Exception {
        Tasks tasks = new Tasks(2);
        tasks.acquirePlace(); // received, its start job has not put it in the map

        assertFalse(tasks.awaitAllPlacesFree(100, TimeUnit.MILLISECONDS));
        tasks.releasePlace();
        assertTrue(tasks.awaitAllPlacesFree(100, TimeUnit.MILLISECONDS));
        assertTrue(tasks.awaitAllPlacesFree(100, TimeUnit.MILLISECONDS), "the check gives the places back");
    }
}
