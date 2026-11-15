package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.AwsTestRun;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.OcrResult;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Received;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * The worker loop against the real SQS and S3 (design D9), only with {@code mvnw -Paws-tests verify}. The worker runs in
 * the test's process, with {@code credentials=profile}, against images served on localhost. Every queue and object has
 * the prefix of the run and is deleted by {@link AwsTestRun#close()}.
 */
@Tag("aws")
class WorkerLoopAwsTest {
    private static TestServer server;

    private AwsTestRun run;
    private Settings settings;
    private String workerQueue;
    private String resultsQueue;
    private Queues queues;
    private Thread workerThread;
    private final AtomicInteger status = new AtomicInteger(Integer.MIN_VALUE);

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
        run = AwsTestRun.create();
        queues = run.queues();
        settings = SettingsLoader.fromFile(Path.of(System.getProperty("settings.file")));
        run.createBucket();
        workerQueue = run.createWorkerQueue();
        resultsQueue = run.createResultsQueue();
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        if (workerThread != null && workerThread.isAlive()) {
            run.sqs().deleteQueue(r -> r.queueUrl(workerQueue)); // the way a worker ends
            workerThread.join(60_000);
        }
        run.close();
    }

    /** Starts Worker.run in a thread: real credentials check, real clients, the real log; the engine is the given one. */
    private void startWorker(java.util.function.Function<Path, Engine> engines) {
        Worker.Environment production = Worker.Environment.production();
        Worker.Environment environment = new Worker.Environment(production.credentialsCheck(), production.sqsFactory(),
                production.s3Factory(), production.ec2Factory(), engines, production.sleeper(), production.log(),
                production.extendInterval(), production.visibilityTimeoutSeconds(), production.processingLimit(),
                production.watchInterval());
        List<String> args = new ArrayList<>();
        settings.toMap().forEach((key, value) -> args.add(key + "=" + (key.equals(Settings.KEY_BUCKET) ? run.bucket() : value)));
        args.add("ocr.tessdata=" + folderOfTessdata());
        args.add("credentials=profile");
        args.add("queue.worker=" + workerQueue);
        args.add("queue.results=" + resultsQueue);
        args.add("environment=local");
        workerThread = new Thread(() -> status.set(Worker.run(args.toArray(new String[0]), System.err, environment)),
                "worker-main");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    /** The folder of eng.traineddata for the startup check; the fake engines never read it. */
    private static String folderOfTessdata() {
        String repo = System.getProperty("tessdata.repo.dir");
        return Path.of(repo).normalize().toString().replace('\\', '/');
    }

    private static boolean hasTessdata() {
        String repo = System.getProperty("tessdata.repo.dir");
        return repo != null && java.nio.file.Files.isRegularFile(Path.of(repo, "eng.traineddata"));
    }

    private void sendTask(UUID task, int line, String link) {
        queues.send(workerQueue, new ImageTask(task, line, link));
    }

    /** The next result of the results queue, waiting up to the given time (each receive is a long poll of 20 seconds). */
    private Optional<OcrResult> awaitResult(Duration within) {
        long deadline = System.nanoTime() + within.toNanos();
        while (System.nanoTime() < deadline) {
            Optional<Received> received = queues.receive(resultsQueue, OcrResult.class);
            if (received.isPresent()) {
                queues.delete(resultsQueue, received.get().receiptHandle());
                return Optional.of((OcrResult) received.get().message());
            }
        }
        return Optional.empty();
    }

    private int count(String url, QueueAttributeName name) {
        return Integer.parseInt(run.sqs().getQueueAttributes(r -> r.queueUrl(url).attributeNames(name)).attributes().get(name));
    }

    /** True when the queue has no message, visible or in flight; the counts are approximate, so it waits for 0 twice. */
    private boolean awaitEmpty(String url) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        int zeros = 0;
        while (System.nanoTime() < deadline) {
            boolean empty = count(url, QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES) == 0
                    && count(url, QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE) == 0;
            zeros = empty ? zeros + 1 : 0;
            if (zeros >= 2) {
                return true;
            }
            Thread.sleep(2000);
        }
        return false;
    }

    @Test
    void aReadableImageGivesTheTextObjectTheResultAndAnEmptyWorkerQueue() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(hasTessdata(), "eng.traineddata not found (0014)");
        UUID task = UUID.randomUUID();
        startWorker(path -> new TesseractEngine(path));
        sendTask(task, 7, server.url("/image.png"));

        OcrResult result = awaitResult(Duration.ofSeconds(90)).orElseThrow(() -> new AssertionError("no result in 90 seconds"));

        assertTrue(result.success(), String.valueOf(result));
        assertEquals(7, result.lineNumber());
        S3Location location = result.textLocation();
        assertEquals(run.bucket(), location.bucket());
        assertEquals("tasks/" + task + "/texts/7.txt", location.key());
        String text = new String(run.storage().readBytes(location).orElseThrow(), StandardCharsets.UTF_8);
        assertTrue(text.contains("HELLO"), text);
        assertTrue(awaitEmpty(workerQueue), "the worker queue is not empty");
    }

    @Test
    void a404GivesAnErrorResultAndTheMessageIsGone() throws Exception {
        startWorker(path -> new FakeEngine("unused"));
        UUID task = UUID.randomUUID();
        sendTask(task, 1, server.url("/status/404"));

        OcrResult result = awaitResult(Duration.ofSeconds(90)).orElseThrow(() -> new AssertionError("no result in 90 seconds"));

        assertFalse(result.success());
        assertEquals("HTTP 404", result.errorDescription());
        assertTrue(awaitEmpty(workerQueue), "the worker queue is not empty");
    }

    @Test
    void a503EveryTimeEndsWithFailedAfter3AttemptsByTheRealReceiveCount() throws Exception {
        startWorker(path -> new FakeEngine("unused"));
        sendTask(UUID.randomUUID(), 1, server.url("/status/503"));

        OcrResult result = awaitResult(Duration.ofSeconds(90)).orElseThrow(() -> new AssertionError("no result in 90 seconds"));

        assertFalse(result.success());
        assertEquals("failed after 3 attempts", result.errorDescription());
        assertTrue(awaitEmpty(workerQueue), "the worker queue is not empty");
        assertTrue(awaitResult(Duration.ofSeconds(25)).isEmpty(), "exactly one result");
    }

    /** About 75 seconds: the visibility timeout of the queue is 60, so only the extension keeps the message hidden. */
    @Test
    void aRecognizerThatTakes70SecondsGetsNoSecondReceiveAndOneResult() throws Exception {
        AtomicInteger recognizeCalls = new AtomicInteger();
        startWorker(path -> new FakeEngine(image -> {
            recognizeCalls.incrementAndGet();
            try {
                Thread.sleep(70_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "SLOW";
        }));
        sendTask(UUID.randomUUID(), 1, server.url("/image.png"));

        OcrResult result = awaitResult(Duration.ofSeconds(150)).orElseThrow(() -> new AssertionError("no result in 150 seconds"));

        assertTrue(result.success(), String.valueOf(result));
        assertEquals(1, recognizeCalls.get(), "the message was received a second time during the processing");
        assertTrue(awaitEmpty(workerQueue), "the worker queue is not empty");
    }

    /**
     * The codes of a receipt handle on the real SQS (0021, task 9.1): an extension after the message was deleted, and an
     * extension with the receipt handle of an earlier receive after the message was received again. The codes are
     * printed, to be recorded in docs/experiments/aws-environment-test.md. If a code is not in the set, the test fails
     * and the student decides: the set is not changed by the test.
     */
    @Test
    void theCodesOfAnExtensionWithAHandleThatIsNoLongerValidAreRecognized() {
        String url = workerQueue;
        UUID task = UUID.randomUUID();

        sendTask(task, 1, "http://example.invalid/a.png");
        Received first = queues.receive(url, ImageTask.class).orElseThrow();
        queues.delete(url, first.receiptHandle());
        String afterDelete = codeOf(() -> queues.setVisibility(url, first.receiptHandle(), 60));

        sendTask(task, 2, "http://example.invalid/b.png");
        Received old = queues.receive(url, ImageTask.class).orElseThrow();
        queues.release(url, old.receiptHandle());
        Received again = queues.receive(url, ImageTask.class).orElseThrow();
        String oldHandle = codeOf(() -> queues.setVisibility(url, old.receiptHandle(), 60));
        queues.delete(url, again.receiptHandle());

        System.out.println("RECEIPT-HANDLE CODES: extension after delete = " + afterDelete
                + "; extension with the handle of an earlier receive = " + oldHandle);
        assertNotNull(afterDelete);
        assertNotNull(oldHandle);
        for (String code : new String[] {afterDelete, oldHandle}) {
            if (!code.equals("NO ERROR")) {
                assertTrue(code.startsWith("recognized:"), "a code that isReceiptHandleError does not recognize: " + code);
            }
        }
    }

    private static String codeOf(Runnable call) {
        try {
            call.run();
            return "NO ERROR";
        } catch (software.amazon.awssdk.awscore.exception.AwsServiceException e) {
            String code = e.awsErrorDetails() == null ? "(no details) " + e.getClass().getSimpleName()
                    : e.awsErrorDetails().errorCode() + " (" + e.getClass().getSimpleName() + ", HTTP " + e.statusCode() + ")";
            return (AwsErrors.isReceiptHandleCallError(e) ? "recognized:" : "NOT RECOGNIZED:") + " " + code;
        }
    }

    @Test
    void theWorkerQueueDeletedWhileTheWorkerRunsEndsTheWorkerWithStatus1() throws Exception {
        startWorker(path -> new FakeEngine("unused"));
        Thread.sleep(3000); // the first receives are in flight

        run.sqs().deleteQueue(r -> r.queueUrl(workerQueue));
        workerThread.join(90_000);

        assertFalse(workerThread.isAlive(), "the worker did not end within 90 seconds");
        assertEquals(1, status.get());
    }
}
