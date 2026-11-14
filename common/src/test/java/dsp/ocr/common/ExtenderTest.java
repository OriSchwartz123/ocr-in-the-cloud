package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;

/** The Extender on FakeSqs, with milliseconds instead of seconds (worker-loop task 6.1, moved to common by manager-core task 3.5). */
class ExtenderTest {
    private static final UUID TASK = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final Duration INTERVAL = Duration.ofMillis(30);

    private final FakeSqs sqs = new FakeSqs();
    private final Queues queues = new Queues(sqs);
    private final RecordingLog log = new RecordingLog();
    private final TestStop stop = new TestStop();
    private final List<Extender> extenders = new ArrayList<>();
    private String queueUrl;

    @BeforeEach
    void setUp() {
        queueUrl = queues.createWorkerQueue("w");
    }

    @AfterEach
    void tearDown() {
        extenders.forEach(Extender::close);
    }

    private Extender extender(Duration limit) {
        Extender extender = new Extender(queues, stop, log, INTERVAL, 60, limit);
        extenders.add(extender);
        return extender;
    }

    /** The description that the worker gives its messages: the same words as its log lines have always had. */
    private static String task(int line) {
        return "link http://x/" + line + ".png, task ID " + TASK + ", line " + line;
    }

    private static void waitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("the condition did not become true within 10 seconds");
            }
            pause(5);
        }
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private long extensionsOf(String handle) {
        synchronized (sqs) {
            return sqs.visibilityRequests.stream().filter(r -> r.receiptHandle().equals(handle)).count();
        }
    }

    @Test
    void aRegisteredMessageGetsTheTimeoutValueEveryInterval() {
        Extender extender = extender(Duration.ofMinutes(5));
        extender.register(queueUrl, "h1", task(1));

        waitUntil(() -> extensionsOf("h1") >= 3);

        synchronized (sqs) {
            for (ChangeMessageVisibilityRequest r : sqs.visibilityRequests) {
                assertEquals(60, r.visibilityTimeout());
                assertEquals(queueUrl, r.queueUrl());
            }
        }
    }

    @Test
    void afterRemoveNoRequestIsMadeForTheMessage() {
        Extender extender = extender(Duration.ofMinutes(5));
        extender.register(queueUrl, "h1", task(1));
        waitUntil(() -> extensionsOf("h1") >= 1);

        extender.remove("h1");
        long after = extensionsOf("h1");
        pause(150);

        assertEquals(after, extensionsOf("h1"));
    }

    @Test
    void removeDuringARoundReturnsOnlyAfterTheExtensionInProgressAndNoneFollows() throws Exception {
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean extensionRunning = new AtomicBoolean();
        // An extension that blocks inside changeMessageVisibility: the first call blocks until the test lets it go.
        Queues blocking = new Queues(blockingOnFirstVisibility(inside, release, extensionRunning));
        Extender extender = new Extender(blocking, stop, log, INTERVAL, 60, Duration.ofMinutes(5));
        extenders.add(extender);
        extender.register(queueUrl, "h1", task(1));
        assertTrue(inside.await(10, TimeUnit.SECONDS));

        AtomicBoolean removed = new AtomicBoolean();
        Thread remover = new Thread(() -> {
            extender.remove("h1");
            removed.set(true);
        });
        remover.start();
        pause(100);
        assertFalse(removed.get(), "remove must wait for the extension in progress");
        assertTrue(extensionRunning.get());

        release.countDown();
        remover.join(10_000);
        assertTrue(removed.get());
        long countAtRemoval = extensionsOf("h1");
        pause(150);
        assertEquals(countAtRemoval, extensionsOf("h1"), "no extension after the removal");
    }

    /** A client whose first changeMessageVisibility waits for the test, and then goes to the fake. */
    private software.amazon.awssdk.services.sqs.SqsClient blockingOnFirstVisibility(CountDownLatch inside,
                                                                                    CountDownLatch release,
                                                                                    AtomicBoolean running) {
        AtomicBoolean first = new AtomicBoolean(true);
        return (software.amazon.awssdk.services.sqs.SqsClient) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {software.amazon.awssdk.services.sqs.SqsClient.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("changeMessageVisibility") && first.getAndSet(false)) {
                        running.set(true);
                        inside.countDown();
                        release.await();
                        running.set(false);
                    }
                    try {
                        return method.invoke(sqs, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    @Test
    void twoMessagesAreBothExtendedAndAFailureOnTheFirstDoesNotStopTheSecondOrTheNextRound() {
        sqs.failNext("changeMessageVisibility", AwsFailures.network());
        Extender extender = extender(Duration.ofMinutes(5));
        extender.register(queueUrl, "h1", task(1));
        extender.register(queueUrl, "h2", task(2));

        waitUntil(() -> extensionsOf("h1") >= 2 && extensionsOf("h2") >= 2);

        assertTrue(log.warnings.stream().anyMatch(l -> l.contains("line 1") || l.contains("line 2")), log.warnings.toString());
        assertFalse(stop.isStopped());
    }

    @Test
    void aMessageOlderThanTheLimitIsNoLongerExtendedAndAnErrorNamesItsLinkTaskAndLine() {
        Extender extender = extender(Duration.ofMillis(100));
        extender.register(queueUrl, "h1", task(9));

        waitUntil(() -> log.errors.stream().anyMatch(l -> l.contains("http://x/9.png")));

        String line = log.errors.stream().filter(l -> l.contains("http://x/9.png")).findFirst().orElseThrow();
        assertTrue(line.contains(TASK.toString()), line);
        assertTrue(line.contains("line 9"), line);
        long count = extensionsOf("h1");
        pause(150);
        assertEquals(count, extensionsOf("h1"));
    }

    @Test
    void aMessageRegisteredWithNoLimitIsExtendedAfterTheTimeOfTheWorkersLimit() {
        AtomicLong now = new AtomicLong();
        Extender extender = new Extender(queues, stop, log, INTERVAL, 60, null, now::get);
        extenders.add(extender);
        extender.register(queueUrl, "h1", task(1));
        waitUntil(() -> extensionsOf("h1") >= 1);
        now.set(Duration.ofHours(12).toNanos());
        long before = extensionsOf("h1");

        waitUntil(() -> extensionsOf("h1") >= before + 2);

        assertEquals(List.of(), log.errors);
        assertFalse(stop.isStopped());
    }

    @Test
    void theFactoryWithoutALimitMakesAnExtenderThatExtendsForEver() {
        Extender extender = Extender.withoutLimit(queues, stop, log, INTERVAL, 60);
        extenders.add(extender);
        extender.register(queueUrl, "h1", task(1));

        waitUntil(() -> extensionsOf("h1") >= 3);

        assertEquals(List.of(), log.errors);
    }

    @Test
    void theLimitIsMeasuredWithTheGivenClock() {
        AtomicLong now = new AtomicLong();
        Extender extender = new Extender(queues, stop, log, INTERVAL, 60, Duration.ofMinutes(5), now::get);
        extenders.add(extender);
        extender.register(queueUrl, "h1", task(1));
        waitUntil(() -> extensionsOf("h1") >= 1);
        now.set(Duration.ofMinutes(5).toNanos() + 1);

        waitUntil(() -> !log.errors.isEmpty());

        assertTrue(log.errors.get(0).contains("300 seconds"), log.errors.get(0));
    }

    @Test
    void aRoundThatThrowsAnUnexpectedExceptionIsLoggedAndTheNextRoundExtendsAgain() {
        sqs.failNext("changeMessageVisibility", new IllegalStateException("boom"));
        Extender extender = extender(Duration.ofMinutes(5));
        extender.register(queueUrl, "h1", task(1));

        waitUntil(() -> extensionsOf("h1") >= 2);

        assertTrue(log.all().contains("boom"), log.all());
    }

    @Test
    void anErrorOfAnEntryThatEscapesTheClassificationIsCaughtByTheRound() {
        // The log itself throws once: this is an exception that no inner handler expects.
        AtomicBoolean thrown = new AtomicBoolean();
        Log throwingOnce = new Log() {
            @Override
            public void info(String message) {
            }

            @Override
            public void warn(String message) {
                if (!thrown.getAndSet(true)) {
                    throw new IllegalStateException("log failure");
                }
            }

            @Override
            public void error(String message) {
                log.error(message);
            }

            @Override
            public void error(String message, Throwable cause) {
                log.error(message, cause);
            }
        };
        sqs.failNext("changeMessageVisibility", AwsFailures.network());
        Extender extender = new Extender(queues, stop, throwingOnce, INTERVAL, 60, Duration.ofMinutes(5));
        extenders.add(extender);
        extender.register(queueUrl, "h1", task(1));

        waitUntil(() -> extensionsOf("h1") >= 2);

        assertTrue(thrown.get());
    }

    @Test
    void aReceiptHandleErrorIsAnExpectedRaceTheEntryIsDroppedAndTheOtherMessageIsStillExtended() {
        for (String code : new String[] {"ReceiptHandleIsInvalid", "MessageNotInflight", "InvalidParameterValue"}) {
            RecordingLog localLog = new RecordingLog();
            FakeSqs localSqs = new FakeSqs();
            Queues localQueues = new Queues(localSqs);
            String url = localQueues.createWorkerQueue("w");
            TestStop localStop = new TestStop();
            localSqs.failNext("changeMessageVisibility", AwsFailures.withCode(code));
            Extender extender = new Extender(localQueues, localStop, localLog, INTERVAL, 60, Duration.ofMinutes(5));
            try {
                extender.register(url, "h1", task(1));
                extender.register(url, "h2", task(2));

                waitUntil(() -> countOf(localSqs, "h2") >= 2 || countOf(localSqs, "h1") >= 2);
                pause(100);

                assertFalse(localStop.isStopped(), code);
                assertTrue(localLog.warnings.stream().anyMatch(l -> l.contains("already deleted")
                        && l.contains("line ")), localLog.warnings.toString());
                // The entry that failed is dropped for good; the other one goes on.
                boolean h1Dropped = countOf(localSqs, "h1") <= 1;
                boolean h2Dropped = countOf(localSqs, "h2") <= 1;
                assertTrue(h1Dropped ^ h2Dropped, code + " h1=" + countOf(localSqs, "h1") + " h2=" + countOf(localSqs, "h2"));
            } finally {
                extender.close();
            }
        }
    }

    private static long countOf(FakeSqs fake, String handle) {
        synchronized (fake) {
            return fake.visibilityRequests.stream().filter(r -> r.receiptHandle().equals(handle)).count();
        }
    }

    @Test
    void aFailureThatWillNotChangeSignalsTheStop() {
        sqs.failNext("changeMessageVisibility", AwsFailures.withCode("ExpiredToken"));
        Extender extender = extender(Duration.ofMinutes(5));
        extender.register(queueUrl, "h1", task(1));

        waitUntil(stop::isStopped);

        assertTrue(stop.reason().contains("expired"));
    }

    @Test
    void threadsThatRegisterAndRemoveWhileRoundsRunCauseNoExceptionAndNoExtensionAfterARemoval() throws Exception {
        Extender extender = extender(Duration.ofMinutes(5));
        List<Thread> threads = new ArrayList<>();
        List<Throwable> failures = new java.util.concurrent.CopyOnWriteArrayList<>();
        for (int t = 0; t < 4; t++) {
            int id = t;
            Thread thread = new Thread(() -> {
                try {
                    for (int i = 0; i < 100; i++) {
                        String handle = "t" + id + "-" + i;
                        extender.register(queueUrl, handle, task(id + 1));
                        pause(1);
                        extender.remove(handle);
                        long atRemoval = extensionsOf(handle);
                        pause(1);
                        if (extensionsOf(handle) != atRemoval) {
                            failures.add(new AssertionError("an extension after the removal of " + handle));
                        }
                    }
                } catch (Throwable e) {
                    failures.add(e);
                }
            });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join(30_000);
        }
        assertEquals(List.of(), failures);
        assertNull(stop.reason());
        assertEquals(List.of(), log.errors);
    }
}
