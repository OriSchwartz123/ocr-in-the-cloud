package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.OcrResult;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Received;
import dsp.ocr.common.Storage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;

/** Tasks 5.1, 5.2 and 6.2 of worker-loop: one image task, on FakeSqs and FakeS3, with the TestServer and a fake recognizer. */
class ImageTaskHandlerTest {
    private static final UUID TASK = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final String BUCKET = "bucket";

    private static TestServer server;

    @TempDir
    Path temp;

    private final FakeSqs sqs = new FakeSqs();
    private final FakeS3 s3 = new FakeS3();
    private final CallLog callLog = new CallLog();
    private final RecordingLog log = new RecordingLog();
    private final WorkerStop stop = new WorkerStop();
    private Queues queues;
    private Storage storage;
    private String workerQueue;
    private String resultsQueue;
    private Extender extender;
    private Function<String, ImageOutcome> processOverride;
    private final AtomicReference<FakeEngine.Action> recognizer = new AtomicReference<>(image -> "HELLO");

    @BeforeAll
    static void start() throws IOException {
        server = new TestServer(TestImages.text("HELLO"));
    }

    @AfterAll
    static void stopServer() {
        server.close();
    }

    @BeforeEach
    void setUp() {
        queues = new Queues(callLog.wrap(sqs));
        storage = new Storage(callLog.wrap(s3));
        workerQueue = queues.createWorkerQueue("t-worker");
        resultsQueue = queues.createQueue("t-results");
        storage.createBucketIfMissing(BUCKET, "us-east-1");
        // Rounds every 60 seconds: none runs during a test, unless the test builds its own extender.
        extender = new Extender(queues, stop, log, Duration.ofSeconds(60), 60, Duration.ofMinutes(5));
        callLog.calls.clear();
    }

    private ImageTaskHandler handler() {
        ImageDownloader downloader = new ImageDownloader(Duration.ofSeconds(5), Duration.ofSeconds(10),
                ImageDownloader.DEFAULT_MAX_BYTES, temp);
        ImageProcessor processor = new ImageProcessor(downloader, image -> recognizer.get().recognize(image));
        Function<String, ImageOutcome> process = processOverride != null ? processOverride : processor::process;
        return new ImageTaskHandler(queues, storage, BUCKET, workerQueue, resultsQueue, process, extender, stop, log);
    }

    /** Sends an image task to the worker queue and receives it with the given receive count. */
    private Received received(String link, int line, int receiveCount) {
        queues.send(workerQueue, new ImageTask(TASK, line, link));
        Received received = queues.receive(workerQueue, ImageTask.class).orElseThrow();
        for (int count = 1; count < receiveCount; count++) {
            queues.release(workerQueue, received.receiptHandle());
            received = queues.receive(workerQueue, ImageTask.class).orElseThrow();
        }
        assertEquals(receiveCount, received.receiveCount());
        callLog.calls.clear();
        sqs.visibilityRequests.clear();
        return received;
    }

    /** The calls of the handler so far, without the receives of the test itself. */
    private List<String> handlerCalls() {
        return callLog.calls.stream().filter(c -> !c.equals("receiveMessage")).toList();
    }

    private OcrResult theResult() {
        Received result = queues.receive(resultsQueue, OcrResult.class).orElseThrow();
        queues.delete(resultsQueue, result.receiptHandle());
        return (OcrResult) result.message();
    }

    private int releases() {
        return (int) sqs.visibilityRequests.stream().filter(r -> r.visibilityTimeout() == 0).count();
    }

    // ---- 5.1

    @Test
    void successUploadsTheTextSendsTheResultAndOnlyThenDeletes() {
        Received received = received(server.url("/image.png"), 7, 1);
        recognizer.set(image -> "HELLO");

        handler().handle(received);
        List<String> order = handlerCalls();

        String key = "tasks/" + TASK + "/texts/7.txt";
        assertArrayEquals("HELLO".getBytes(StandardCharsets.UTF_8), s3.bytes(BUCKET, key));
        OcrResult result = theResult();
        assertTrue(result.success());
        assertEquals(TASK, result.taskId());
        assertEquals(7, result.lineNumber());
        assertEquals(server.url("/image.png"), result.link());
        assertEquals(BUCKET, result.textLocation().bucket());
        assertEquals(key, result.textLocation().key());
        assertEquals(List.of("putObject", "sendMessage", "deleteMessage"), order);
        assertEquals(0, sqs.messageCount(workerQueue));
    }

    @Test
    void anEmptyTextIsAnEmptyObjectAndASuccess() {
        Received received = received(server.url("/image.png"), 1, 1);
        recognizer.set(image -> "");

        handler().handle(received);

        assertArrayEquals(new byte[0], s3.bytes(BUCKET, "tasks/" + TASK + "/texts/1.txt"));
        assertTrue(theResult().success());
    }

    @Test
    void a404GivesAnErrorResultThenADeleteAndNoObject() {
        Received received = received(server.url("/status/404"), 2, 1);

        handler().handle(received);
        List<String> order = handlerCalls();

        OcrResult result = theResult();
        assertFalse(result.success());
        assertEquals("HTTP 404", result.errorDescription());
        assertEquals(List.of("sendMessage", "deleteMessage"), order);
        assertEquals(List.of(), s3.keys(BUCKET));
    }

    @Test
    void a503SendsNothingDeletesNothingReleasesOnceAndLogsTheLinkAndTheReason() {
        String link = server.url("/status/503");
        Received received = received(link, 3, 1);

        handler().handle(received);

        assertEquals(0, sqs.messageCount(resultsQueue));
        assertEquals(0, sqs.deleteRequests.size());
        assertEquals(1, releases());
        assertEquals(1, sqs.messageCount(workerQueue));
        assertTrue(log.warnings.stream().anyMatch(l -> l.contains(link) && l.contains("HTTP 503")
                && l.contains(TASK.toString()) && l.contains("line 3")), log.warnings.toString());
    }

    @Test
    void receiveCount4SendsFailedAfter3AttemptsThenDeletesWithoutDownloading() {
        // The link cannot be reached: a download would give a different description.
        Received received = received("http://127.0.0.1:" + closedPort() + "/a.png", 4, 4);

        handler().handle(received);
        List<String> order = handlerCalls();

        OcrResult result = theResult();
        assertFalse(result.success());
        assertEquals("failed after 3 attempts", result.errorDescription());
        assertEquals(List.of("sendMessage", "deleteMessage"), order);
    }

    @Test
    void receiveCount3IsProcessed() {
        Received received = received(server.url("/image.png"), 5, 3);

        handler().handle(received);

        assertTrue(theResult().success());
    }

    // ---- 5.2

    @Test
    void aFailedUploadSendsNothingReleasesOnceAndThrowsNothing() {
        Received received = received(server.url("/image.png"), 1, 1);
        s3.failNext("putObject", AwsFailures.network());

        handler().handle(received);

        assertEquals(0, sqs.sendRequests.size() - 1); // only the image task that the test itself sent
        assertEquals(0, sqs.messageCount(resultsQueue));
        assertEquals(1, releases());
        assertFalse(stop.isStopped());
    }

    @Test
    void aFailedSendReleasesAndDoesNotDelete() {
        Received received = received(server.url("/image.png"), 1, 1);
        sqs.failNext("sendMessage", AwsFailures.network());

        handler().handle(received);

        assertEquals(0, sqs.deleteRequests.size());
        assertEquals(1, releases());
        assertFalse(stop.isStopped());
    }

    @Test
    void aFailedDeleteIsLoggedAndNotReleased() {
        Received received = received(server.url("/image.png"), 1, 1);
        sqs.failNext("deleteMessage", AwsFailures.network());

        handler().handle(received);

        assertEquals(0, releases());
        assertEquals(1, sqs.messageCount(resultsQueue)); // the result was sent: a duplicate later is harmless (0007)
        assertFalse(log.errors.isEmpty());
        assertFalse(stop.isStopped());
    }

    @Test
    void aFailedReleaseIsLogged() {
        Received received = received(server.url("/status/503"), 1, 1);
        sqs.failNext("changeMessageVisibility", AwsFailures.network());

        handler().handle(received);

        assertFalse(log.errors.isEmpty());
        assertFalse(stop.isStopped());
    }

    @Test
    void aReceiptHandleErrorOnTheDeleteOrTheReleaseIsLoggedAndNotAStop() {
        Received first = received(server.url("/image.png"), 1, 1);
        sqs.failNext("deleteMessage", AwsFailures.withCode("ReceiptHandleIsInvalid"));
        handler().handle(first);
        assertFalse(stop.isStopped());
        assertTrue(log.warnings.stream().anyMatch(l -> l.contains("receipt handle")), log.warnings.toString());

        Received second = received(server.url("/status/503"), 2, 1);
        sqs.failNext("changeMessageVisibility", AwsFailures.withCode("MessageNotInflight"));
        handler().handle(second);
        assertFalse(stop.isStopped());
    }

    @Test
    void invalidParameterValueOnTheDeleteOrTheReleaseIsAHandleErrorAndNotAStop() {
        Received first = received(server.url("/image.png"), 1, 1);
        sqs.failNext("deleteMessage", AwsFailures.withCode("InvalidParameterValue"));
        handler().handle(first);
        assertFalse(stop.isStopped());
        assertTrue(log.warnings.stream().anyMatch(l -> l.contains("receipt handle")), log.warnings.toString());

        Received second = received(server.url("/status/503"), 2, 1);
        sqs.failNext("changeMessageVisibility", AwsFailures.withCode("InvalidParameterValue"));
        handler().handle(second);
        assertFalse(stop.isStopped());
        assertEquals(List.of(), log.errors);
    }

    @Test
    void aMissingQueueOnTheSendIsAStopWithNoRelease() {
        Received received = received(server.url("/image.png"), 1, 1);
        sqs.failNext("sendMessage", QueueDoesNotExistException.builder().message("gone").build());

        handler().handle(received);

        assertTrue(stop.isStopped());
        assertTrue(stop.reason().contains("gone"), stop.reason());
        assertEquals(0, releases());
        assertEquals(0, sqs.deleteRequests.size());
    }

    @Test
    void expiredCredentialsOnTheUploadAreAStopWithNoRelease() {
        Received received = received(server.url("/image.png"), 1, 1);
        s3.failNext("putObject", AwsFailures.withCode("ExpiredToken"));

        handler().handle(received);

        assertTrue(stop.isStopped());
        assertTrue(stop.reason().contains("expired"), stop.reason());
        assertEquals(0, releases());
    }

    @Test
    void aBugOutOfTheProcessorIsLoggedWithItsStackTraceAndTheMessageIsReleased() {
        // ImageProcessor never throws; a function that does stands for a bug in the worker's own code (design D6).
        Received received = received(server.url("/image.png"), 1, 1);
        processOverride = link -> {
            throw new IllegalStateException("bug");
        };

        handler().handle(received);

        assertEquals(1, releases());
        assertFalse(stop.isStopped());
        assertFalse(log.causes.isEmpty());
    }

    // ---- 6.2

    @Test
    void aSlowImageIsExtendedWhileItIsProcessedAndNeverAfterTheDelete() throws Exception {
        extender.close();
        extender = new Extender(queues, stop, log, Duration.ofMillis(40), 60, Duration.ofMinutes(5));
        Received received = received(server.url("/image.png"), 1, 1);
        recognizer.set(image -> {
            sleep(200); // about five intervals
            return "SLOW";
        });

        handler().handle(received);

        int extensions = (int) sqs.visibilityRequests.stream().filter(r -> r.visibilityTimeout() == 60).count();
        assertTrue(extensions >= 3, "extensions: " + extensions);
        int before = sqs.visibilityRequests.size();
        sleep(200);
        assertEquals(before, sqs.visibilityRequests.size(), "no request after the delete");
        assertNull(sqs.visibilityRequests.stream().filter(r -> r.visibilityTimeout() == 0).findAny().orElse(null));
    }

    @Test
    void noExtensionFollowsARelease() throws Exception {
        extender.close();
        extender = new Extender(queues, stop, log, Duration.ofMillis(40), 60, Duration.ofMinutes(5));
        Received received = received(server.url("/status/503"), 1, 1);
        recognizer.set(image -> "unused");

        handler().handle(received);

        int before = sqs.visibilityRequests.size();
        sleep(200);
        assertEquals(before, sqs.visibilityRequests.size(), "no request after the release");
    }

    private static int closedPort() {
        try {
            return TestServer.closedPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
