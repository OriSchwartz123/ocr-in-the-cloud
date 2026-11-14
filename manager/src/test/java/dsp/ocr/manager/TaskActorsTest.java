package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.RecordingLog;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The pool keyed by the task ID (manager-core, task 4.2; design D4, 0022). */
class TaskActorsTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    private final RecordingLog log = new RecordingLog();
    private final List<Throwable> failures = new CopyOnWriteArrayList<>();
    private final List<TaskActors> pools = new ArrayList<>();

    @AfterEach
    void tearDown() {
        pools.forEach(TaskActors::close);
    }

    private TaskActors pool(int threads) {
        TaskActors actors = new TaskActors(threads, log, failures::add);
        pools.add(actors);
        return actors;
    }

    private static void waitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("the condition did not become true within 10 seconds");
            }
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    @Test
    void thePoolHasManagerClientsNThreadsAndAtMostFour() {
        assertEquals(1, TaskActors.threadsFor(1));
        assertEquals(3, TaskActors.threadsFor(3));
        assertEquals(4, TaskActors.threadsFor(4));
        assertEquals(4, TaskActors.threadsFor(9));
        assertEquals(4, TaskActors.threadsFor(1_000_000));
    }

    @Test
    void jobsOfOneTaskHandedOverFromTwoThreadsRunOneAtATimeAndInTheOrderEachThreadHandedThemOver() throws Exception {
        TaskActors actors = pool(4);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch go = new CountDownLatch(1);
        Thread[] submitters = new Thread[2];
        for (int t = 0; t < 2; t++) {
            String name = "t" + t;
            submitters[t] = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                for (int i = 0; i < 50; i++) {
                    int number = i;
                    actors.submit(A, () -> {
                        int now = running.incrementAndGet();
                        maxRunning.accumulateAndGet(now, Math::max);
                        order.add(name + "-" + number);
                        Thread.yield();
                        running.decrementAndGet();
                    });
                }
            });
            submitters[t].start();
        }
        go.countDown();
        for (Thread submitter : submitters) {
            submitter.join();
        }
        waitUntil(() -> order.size() == 100);

        assertEquals(1, maxRunning.get(), "two jobs of one task ran at the same time");
        for (String name : List.of("t0", "t1")) {
            List<Integer> mine = order.stream().filter(o -> o.startsWith(name)).map(o -> Integer.parseInt(o.substring(3))).toList();
            assertEquals(java.util.stream.IntStream.range(0, 50).boxed().toList(), mine, name);
        }
    }

    @Test
    void theStateOfATaskNeedsNoLockOfItsOwn() {
        TaskActors actors = pool(4);
        int[] counter = {0}; // not volatile, not atomic: only the sequence per task protects it
        int jobs = 5000;
        for (int i = 0; i < jobs; i++) {
            actors.submit(A, () -> counter[0]++);
        }
        waitUntil(() -> actors.activeTasks() == 0);
        assertEquals(jobs, counter[0]);
    }

    @Test
    void jobsOfTwoTasksRunAtTheSameTime() throws Exception {
        TaskActors actors = pool(2);
        CountDownLatch bothInside = new CountDownLatch(2);
        CountDownLatch finished = new CountDownLatch(2);
        for (UUID task : List.of(A, B)) {
            actors.submit(task, () -> {
                bothInside.countDown();
                try {
                    // Each job waits for the other: they can finish only if they run at the same time.
                    if (bothInside.await(10, TimeUnit.SECONDS)) {
                        finished.countDown();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }
        assertTrue(finished.await(10, TimeUnit.SECONDS));
    }

    @Test
    void aTaskThatIsBusyDoesNotKeepAThreadFromAnotherTask() throws Exception {
        TaskActors actors = pool(2);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch otherDone = new CountDownLatch(1);
        actors.submit(A, () -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        actors.submit(A, () -> { }); // waits behind the first job of A
        actors.submit(B, otherDone::countDown);

        assertTrue(otherDone.await(10, TimeUnit.SECONDS), "B must run while A's first job is still running");
        release.countDown();
    }

    @Test
    void aJobThatThrowsIsLoggedPassedOnAndTheNextJobOfTheSameTaskStillRuns() {
        TaskActors actors = pool(2);
        IllegalStateException boom = new IllegalStateException("boom");
        AtomicInteger after = new AtomicInteger();
        actors.submit(A, () -> {
            throw boom;
        });
        actors.submit(A, after::incrementAndGet);

        waitUntil(() -> after.get() == 1);

        assertEquals(List.of(boom), failures);
        assertTrue(log.errors.stream().anyMatch(l -> l.contains(A.toString())), log.errors.toString());
    }

    @Test
    void anErrorThatIsNotAnExceptionIsAlsoCaughtAndTheTaskGoesOn() {
        TaskActors actors = pool(1);
        AtomicInteger after = new AtomicInteger();
        actors.submit(A, () -> {
            throw new OutOfMemoryError("test");
        });
        actors.submit(A, after::incrementAndGet);

        waitUntil(() -> after.get() == 1);

        assertEquals(1, failures.size());
    }

    @Test
    void aFailureInTheHandlerOfAFailureDoesNotStopTheTask() {
        TaskActors actors = new TaskActors(1, log, t -> {
            throw new IllegalStateException("handler");
        });
        pools.add(actors);
        AtomicInteger after = new AtomicInteger();
        actors.submit(A, () -> {
            throw new IllegalStateException("job");
        });
        actors.submit(A, after::incrementAndGet);

        waitUntil(() -> after.get() == 1);
    }

    @Test
    void aTaskWithNoJobsLeftIsNoLongerInThePoolAndGetsANewRunLater() {
        TaskActors actors = pool(2);
        AtomicInteger done = new AtomicInteger();
        actors.submit(A, done::incrementAndGet);
        waitUntil(() -> actors.activeTasks() == 0);

        actors.submit(A, done::incrementAndGet);
        waitUntil(() -> done.get() == 2);
        waitUntil(() -> actors.activeTasks() == 0);
    }

    @Test
    void aJobThatSubmitsTheNextJobOfItsOwnTaskRunsItAfterItself() {
        TaskActors actors = pool(2);
        List<String> order = new CopyOnWriteArrayList<>();
        actors.submit(A, () -> {
            order.add("first");
            actors.submit(A, () -> order.add("next"));
            actors.submit(B, () -> order.add("other"));
            order.add("first-end");
        });

        waitUntil(() -> order.size() == 4);

        assertTrue(order.indexOf("first-end") < order.indexOf("next"), order.toString());
    }

    @Test
    void aJobSubmittedLaterRunsAfterTheDelayAndInTheSequenceOfItsTask() {
        TaskActors actors = pool(2);
        List<String> order = new CopyOnWriteArrayList<>();
        actors.submitLater(A, () -> order.add("later"), Duration.ofMillis(100));
        actors.submit(A, () -> order.add("now"));

        waitUntil(() -> order.size() == 2);

        assertEquals(List.of("now", "later"), order);
    }

    @Test
    void afterCloseNothingIsStartedAndNothingThrows() {
        TaskActors actors = pool(1);
        actors.close();
        AtomicInteger ran = new AtomicInteger();

        actors.submit(A, ran::incrementAndGet);
        actors.submitLater(A, ran::incrementAndGet, Duration.ofMillis(1));

        assertEquals(0, ran.get());
        assertEquals(0, actors.activeTasks());
    }
}
