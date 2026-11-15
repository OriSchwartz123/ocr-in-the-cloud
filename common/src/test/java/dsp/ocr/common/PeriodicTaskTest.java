package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;

/** Tasks 4.4 and 4.5 of ec2-deployment, moved to the shared module by scaling-and-lifecycle 1.1 (0002, 0003, 0021): one thread, a round that fails does not end the rounds, and rounds never overlap. */
class PeriodicTaskTest {
    private final RecordingLog log = new RecordingLog();
    private final TestStop stop = new TestStop();
    private PeriodicTask task;

    @AfterEach
    void close() {
        if (task != null) {
            task.close();
        }
    }

    private static boolean awaitCount(AtomicInteger counter, int atLeast) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (counter.get() < atLeast && System.nanoTime() < end) {
            Thread.sleep(5);
        }
        return counter.get() >= atLeast;
    }

    private static AwsServiceException withCode(String code) {
        return (AwsServiceException) AwsServiceException.builder().message("test")
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).build();
    }

    @Test
    void theRoundRunsAgainAndAgainAtTheInterval() throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("test", Duration.ofMillis(10), rounds::incrementAndGet, "EC2", log, stop);
        task.start();
        assertTrue(awaitCount(rounds, 3));
    }

    @Test
    void nothingRunsBeforeStart() throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("test", Duration.ofMillis(5), rounds::incrementAndGet, "EC2", log, stop);
        Thread.sleep(50);
        assertEquals(0, rounds.get());
    }

    @Test
    void aRoundThatThrowsIsLoggedAndTheNextRoundRuns() throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("test", Duration.ofMillis(10), () -> {
            if (rounds.incrementAndGet() == 1) {
                throw new IllegalStateException("one bad round");
            }
        }, "EC2", log, stop);
        task.start();
        assertTrue(awaitCount(rounds, 3));
        assertTrue(log.anyContains("one bad round") || log.errors.stream().anyMatch(e -> e.contains("test")), log.all());
        assertFalse(stop.isStopped());
    }

    @Test
    void anErrorThatIsNotAnExceptionIsAlsoCaught() throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("test", Duration.ofMillis(10), () -> {
            if (rounds.incrementAndGet() == 1) {
                throw new AssertionError("an error, not an exception");
            }
        }, "EC2", log, stop);
        task.start();
        assertTrue(awaitCount(rounds, 3));
        assertFalse(stop.isStopped());
    }

    @Test
    void aFailureThatWillNotChangeStopsTheManagerAndNamesTheCall() throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("heartbeat", Duration.ofMillis(10), () -> {
            rounds.incrementAndGet();
            throw withCode("UnauthorizedOperation");
        }, "EC2", log, stop);
        task.start();
        assertTrue(awaitCount(rounds, 1));
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!stop.isStopped() && System.nanoTime() < end) {
            Thread.sleep(5);
        }
        assertTrue(stop.isStopped());
        assertTrue(stop.reason().contains("permanent access failure"), stop.reason());
    }

    @Test
    void expiredCredentialsStopTheManager() throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("heartbeat", Duration.ofMillis(10), () -> {
            rounds.incrementAndGet();
            throw withCode("ExpiredToken");
        }, "EC2", log, stop);
        task.start();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!stop.isStopped() && System.nanoTime() < end) {
            Thread.sleep(5);
        }
        assertTrue(stop.isStopped());
        assertTrue(stop.reason().contains("expired"), stop.reason());
    }

    @Test
    void runNowRunsARoundWithoutWaitingForTheInterval() throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("test", Duration.ofHours(1), rounds::incrementAndGet, "EC2", log, stop);
        task.start();
        task.runNow();
        assertTrue(awaitCount(rounds, 1));
    }

    @Test
    void roundsNeverOverlapWhateverTheNumberOfRequests() throws Exception {
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("test", Duration.ofMillis(5), () -> {
            int now = inside.incrementAndGet();
            maxInside.accumulateAndGet(now, Math::max);
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            inside.decrementAndGet();
            rounds.incrementAndGet();
        }, "EC2", log, stop);
        task.start();
        Thread[] callers = new Thread[8];
        CountDownLatch go = new CountDownLatch(1);
        for (int i = 0; i < callers.length; i++) {
            callers[i] = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                for (int j = 0; j < 5; j++) {
                    task.runNow();
                }
            });
            callers[i].start();
        }
        go.countDown();
        for (Thread caller : callers) {
            caller.join();
        }
        assertTrue(awaitCount(rounds, 10));
        assertEquals(1, maxInside.get());
    }

    @Test
    void runNowAfterCloseDoesNothingAndDoesNotThrow() {
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("test", Duration.ofHours(1), rounds::incrementAndGet, "EC2", log, stop);
        task.start();
        task.close();
        task.runNow();
        assertEquals(0, rounds.get());
    }

    @Test
    void closeEndsTheThread() throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("test", Duration.ofMillis(5), rounds::incrementAndGet, "EC2", log, stop);
        task.start();
        assertTrue(awaitCount(rounds, 2));
        task.close();
        int after = rounds.get();
        Thread.sleep(60);
        assertEquals(after, rounds.get());
        assertFalse(Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().equals("periodic-test") && t.isAlive()));
    }

    // ---- scaling-and-lifecycle, E4: a round that close() cuts short is not a failure

    @Test
    void aRoundThatCloseCutsShortIsLoggedAsInformationAndNotAsAnError() throws Exception {
        java.util.concurrent.CountDownLatch inside = new java.util.concurrent.CountDownLatch(1);
        task = new PeriodicTask("scaling", Duration.ofHours(1), () -> {
            inside.countDown();
            try {
                Thread.sleep(60_000);          // a call to EC2 that the interrupt of close() aborts
            } catch (InterruptedException e) {
                throw new IllegalStateException("aborted by the interrupt", e);
            }
        }, "EC2", log, stop);
        task.start();
        task.runNow();
        assertTrue(inside.await(10, TimeUnit.SECONDS));

        task.close();

        assertTrue(log.errors.isEmpty(), "no error: " + log.errors);
        assertTrue(log.infos.stream().anyMatch(l -> l.contains("scaling") && l.contains("cut short")), log.infos.toString());
        assertFalse(stop.isStopped());
    }

    @Test
    void aRoundThatFailsWhileTheTaskIsNotClosingIsStillAnError() throws Exception {
        AtomicInteger rounds = new AtomicInteger();
        task = new PeriodicTask("scaling", Duration.ofMillis(10), () -> {
            rounds.incrementAndGet();
            throw new IllegalStateException("a real failure");
        }, "EC2", log, stop);
        task.start();
        assertTrue(awaitCount(rounds, 1));
        assertTrue(log.errors.stream().anyMatch(l -> l.contains("scaling") && l.contains("a round failed")), log.errors.toString());
    }
}
