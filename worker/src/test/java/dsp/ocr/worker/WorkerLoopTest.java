package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.ImageTask;
import dsp.ocr.common.OcrResult;
import dsp.ocr.common.Received;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;

/** Task 7.1 of worker-loop: the threads, the loop and the end of Worker.run, on the fakes. */
class WorkerLoopTest {
    private static final UUID TASK = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static TestServer server;

    @TempDir
    Path folder;

    private TestEnvironment env;

    @BeforeAll
    static void start() throws IOException {
        server = new TestServer(TestImages.text("HELLO"));
    }

    @AfterAll
    static void stopServer() {
        server.close();
    }

    @BeforeEach
    void setUp() throws IOException {
        env = new TestEnvironment(folder);
    }

    private void sendTask(int line, String link) {
        env.queues.send(env.workerQueue, new ImageTask(TASK, line, link));
    }

    private List<OcrResult> resultsSoFar() {
        List<OcrResult> results = new ArrayList<>();
        while (true) {
            var received = env.queues.receive(env.resultsQueue, OcrResult.class);
            if (received.isEmpty()) {
                return results;
            }
            Received r = received.get();
            env.queues.delete(env.resultsQueue, r.receiptHandle());
            results.add((OcrResult) r.message());
        }
    }

    private List<OcrResult> waitForResults(int count) {
        List<OcrResult> all = new ArrayList<>();
        TestEnvironment.waitUntil(() -> {
            all.addAll(resultsSoFar());
            return all.size() >= count;
        });
        return all;
    }

    @Test
    void aSlowDownloadDoesNotStopAnotherImage() {
        sendTask(1, server.url("/slow"));
        sendTask(2, server.url("/image.png"));
        TestEnvironment.Running running = env.new Running();

        List<OcrResult> first = waitForResults(1);
        assertEquals(1, first.size());
        assertEquals(2, first.get(0).lineNumber(), "the readable image is done while the slow download is still waiting");
        assertTrue(first.get(0).success());

        server.slowGate.countDown();
        List<OcrResult> second = waitForResults(1);
        assertEquals(1, second.get(0).lineNumber());
        assertEquals(1, running.endByDeletingTheWorkerQueue());
    }

    @Test
    void aFailedReceiveIsLoggedAndThePauseIs20SecondsAndAnEmptyReceiveHasNone() {
        env.sqs.failNext("receiveMessage", AwsFailures.network());
        TestEnvironment.Running running = env.new Running();

        TestEnvironment.waitUntil(() -> !env.pauses.isEmpty());
        int receivesAtFirstPause = env.sqs.receiveRequests.size();
        TestEnvironment.waitUntil(() -> env.sqs.receiveRequests.size() >= receivesAtFirstPause + 5);

        assertEquals(List.of(Duration.ofSeconds(20)), env.pauses);
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("SdkClientException")), env.log.errors.toString());
        assertEquals(1, running.endByDeletingTheWorkerQueue());
    }

    @Test
    void aMissingQueueOnAReceiveStopsTheWorkerWithStatus1AndNoFurtherCall() {
        env.sqs.failNext("receiveMessage", QueueDoesNotExistException.builder().message("gone").build());

        int status = env.new Running().await();

        assertEquals(1, status);
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("queues of its manager are gone")), env.log.errors.toString());
        int calls = env.callLog.calls.size();
        pause(150);
        assertEquals(calls, env.callLog.calls.size(), "no call to SQS or S3 after the end");
        env.engines.forEach(e -> assertTrue(e.closed.get()));
    }

    @Test
    void expiredCredentialsOnAReceiveStopTheWorkerAndTheLogSaysSo() {
        env.sqs.failNext("receiveMessage", AwsFailures.withCode("ExpiredToken"));

        assertEquals(1, env.new Running().await());

        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("credentials have expired")), env.log.errors.toString());
    }

    @Test
    void anExtensionThatFailsOnAReceiptHandleDoesNotStopTheWorker() {
        env.extendInterval = Duration.ofMillis(30);
        env.engineFactory = tessdata -> new FakeEngine(image -> {
            pause(200);
            return "TEXT";
        });
        env.sqs.failNext("changeMessageVisibility", AwsFailures.withCode("ReceiptHandleIsInvalid"));
        sendTask(1, server.url("/image.png"));
        sendTask(2, server.url("/image.png"));
        TestEnvironment.Running running = env.new Running();

        List<OcrResult> results = waitForResults(2);

        assertEquals(2, results.size());
        assertTrue(results.stream().allMatch(OcrResult::success));
        assertTrue(running.thread.isAlive(), "the worker is still running");
        assertTrue(env.log.warnings.stream().anyMatch(l -> l.contains("already deleted")), env.log.warnings.toString());
        assertEquals(1, running.endByDeletingTheWorkerQueue());
    }

    @Test
    void aRuntimeExceptionOfARecognizerReleasesTheMessageAndTheThreadGoesOn() {
        env.engineFactory = tessdata -> new FakeEngine(image -> {
            throw new IllegalStateException("boom");
        });
        sendTask(1, server.url("/image.png"));
        TestEnvironment.Running running = env.new Running();

        // Released on every attempt; the fourth receive ends it with an error result (0007).
        List<OcrResult> results = waitForResults(1);

        assertFalse(results.get(0).success());
        assertEquals("failed after 3 attempts", results.get(0).errorDescription());
        assertEquals(3, env.sqs.visibilityRequests.stream().filter(r -> r.visibilityTimeout() == 0).count());
        // The unknown exception is logged with its stack trace (P3), once for each of the three processings.
        assertEquals(3, env.log.causes.stream().filter(c -> c instanceof IllegalStateException).count());
        assertEquals(1, running.endByDeletingTheWorkerQueue());
    }

    // ---- Task 5.1 of ec2-deployment (0024): one info line per image

    /** The info lines of the worker's log that are about the given line of the task. */
    private List<String> imageLines(int line) {
        return env.log.infos.stream().filter(l -> l.contains(TASK.toString()) && l.contains("line " + line + ":")).toList();
    }

    @Test
    void aSuccessfulImageHasOneInfoLineWithTheTaskIdTheLineNumberTheOutcomeAndTheTwoTimes() {
        sendTask(3, server.url("/image.png"));
        TestEnvironment.Running running = env.new Running();

        waitForResults(1);

        List<String> lines = imageLines(3);
        assertEquals(1, lines.size(), env.log.infos.toString());
        assertTrue(lines.get(0).matches(".*image " + TASK + " line 3: success, download \\d+ ms, ocr \\d+ ms.*"), lines.get(0));
        assertEquals(1, running.endByDeletingTheWorkerQueue());
    }

    @Test
    void aPermanentErrorHasOneInfoLineWithTheOutcomeAndTheTimeOfTheDownloadOnly() {
        sendTask(4, server.url("/status/404"));
        TestEnvironment.Running running = env.new Running();

        assertFalse(waitForResults(1).get(0).success());

        List<String> lines = imageLines(4);
        assertEquals(1, lines.size(), env.log.infos.toString());
        assertTrue(lines.get(0).matches(".*image " + TASK + " line 4: permanent error, download \\d+ ms, no ocr.*"), lines.get(0));
        assertEquals(1, running.endByDeletingTheWorkerQueue());
    }

    @Test
    void aTransientErrorHasOneInfoLineForEveryProcessingOfTheImage() {
        sendTask(5, server.url("/status/503"));
        TestEnvironment.Running running = env.new Running();

        // Released on every attempt; the fourth receive ends it with an error result (0007), and processes nothing.
        assertEquals("failed after 3 attempts", waitForResults(1).get(0).errorDescription());

        List<String> lines = imageLines(5);
        assertEquals(3, lines.size(), env.log.infos.toString());
        lines.forEach(l -> assertTrue(l.matches(".*image " + TASK + " line 5: transient error, download \\d+ ms, no ocr.*"), l));
        assertEquals(1, running.endByDeletingTheWorkerQueue());
    }

    @Test
    void aFailureOfTheOcrIsALineWithBothTimes() {
        env.engineFactory = tessdata -> new FakeEngine(image -> {
            throw new IllegalStateException("boom");
        });
        sendTask(6, server.url("/image.png"));
        TestEnvironment.Running running = env.new Running();

        waitForResults(1);

        assertTrue(imageLines(6).stream().allMatch(l -> l.matches(".*line 6: transient error, download \\d+ ms, ocr \\d+ ms.*")),
                imageLines(6).toString());
        assertEquals(3, imageLines(6).size());
        assertEquals(1, running.endByDeletingTheWorkerQueue());
    }

    @Test
    void aValueOfTheCredentialsArgumentIsNeverPrinted() {
        int status = Worker.run(env.arguments("credentials=NOT-A-REAL-VALUE"), env.err, env.environment());

        assertEquals(1, status);
        assertFalse(env.errText().contains("NOT-A-REAL-VALUE"), env.errText());
        assertFalse(env.log.anyContains("NOT-A-REAL-VALUE"));
    }

    private static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
