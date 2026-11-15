package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Task 4.2 of scaling-and-lifecycle (0008): the three triggers of the shutdown lead into one request; the first one wins. */
class ManagerStopTest {
    @Test
    void noTriggerBeforeTheFirstRequest() {
        ManagerStop stop = new ManagerStop();
        assertFalse(stop.isShutdownRequested());
        assertNull(stop.shutdownTrigger());
    }

    @Test
    void theFirstRequestWinsAndLaterOnesChangeNothingAndSayNo() {
        ManagerStop stop = new ManagerStop();
        assertTrue(stop.requestShutdown("the tag"));
        assertFalse(stop.requestShutdown("a terminate message"));
        assertFalse(stop.requestShutdown("no clients"));
        assertTrue(stop.isShutdownRequested());
        assertEquals("the tag", stop.shutdownTrigger());
    }

    @Test
    void aRequestWakesTheThreadThatWaitsForAReasonToEnd() throws Exception {
        ManagerStop stop = new ManagerStop();
        CountDownLatch woke = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            try {
                stop.await();
                woke.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        waiter.start();
        stop.requestShutdown("the tag");
        assertTrue(woke.await(5, TimeUnit.SECONDS));
    }

    @Test
    void severalThreadsRequestingAtOnceGiveExactlyOneWinner() throws Exception {
        ManagerStop stop = new ManagerStop();
        AtomicInteger winners = new AtomicInteger();
        CountDownLatch go = new CountDownLatch(1);
        Thread[] threads = new Thread[8];
        for (int i = 0; i < threads.length; i++) {
            String trigger = "trigger " + i;
            threads[i] = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                if (stop.requestShutdown(trigger)) {
                    winners.incrementAndGet();
                }
            });
            threads[i].start();
        }
        go.countDown();
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(1, winners.get());
    }

    @Test
    void aFailureThatWillNotChangeStillStopsTheManagerWithItsOwnReasonAfterAShutdownRequest() {
        ManagerStop stop = new ManagerStop();
        stop.requestShutdown("the tag");
        stop.stop("a queue does not exist");
        assertTrue(stop.isStopped());
        assertEquals("a queue does not exist", stop.reason());
        assertEquals("the tag", stop.shutdownTrigger());
    }
}
