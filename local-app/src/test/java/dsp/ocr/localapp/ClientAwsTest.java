package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsTestRun;
import dsp.ocr.common.Done;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Received;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.SummaryLine;
import dsp.ocr.common.SummaryLineCodec;
import dsp.ocr.common.Terminate;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;

/**
 * The client against the real SQS and S3 (design D7, proposal P1), only with {@code mvnw -Paws-tests verify}. The
 * client runs with the names and the bucket of an {@link AwsTestRun}, never with the system's own. A thread plays the
 * manager. Whatever the client creates is deleted by {@link AwsTestRun#close()}, also when a test fails.
 */
@Tag("aws")
class ClientAwsTest {
    private static final String HEBREW = "שלום עולם";

    @TempDir
    Path dir;

    private AwsTestRun run;
    private ClientAws aws;
    private UUID taskId;
    private Path input;
    private Path output;
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    private final AtomicReference<Throwable> managerFailure = new AtomicReference<>();
    private Thread managerThread;

    @BeforeEach
    void setUp() throws Exception {
        run = AwsTestRun.create();
        run.expectBucket();   // the client creates the bucket; the run deletes it
        aws = new ClientAws(run.queues(), run.storage(), run.names(), run.bucket(), run.region());
        taskId = UUID.randomUUID();
        input = dir.resolve("input.txt");
        Files.writeString(input, "http://x/1.png\nhttp://x/2.png\nhttp://x/3.png\n");
        output = dir.resolve("out.html");
        System.out.println("ClientAwsTest: runId=" + run.runId() + " taskId=" + taskId);
    }

    @AfterEach
    void tearDown() {
        if (managerThread != null) {
            managerThread.interrupt();
        }
        run.close();
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    /** Starts the thread that plays the manager. {@code summary} turns the lines of the run into the summary file. */
    private void startManager(Function<String, byte[]> summary) {
        managerThread = new Thread(() -> {
            try {
                playManager(summary);
            } catch (Throwable t) {
                managerFailure.set(t);
            }
        }, "manager-thread");
        managerThread.setDaemon(true);
        managerThread.start();
    }

    private void playManager(Function<String, byte[]> summary) throws Exception {
        Queues queues = run.queues();
        String inputQueueUrl = null;
        for (int i = 0; i < 60 && inputQueueUrl == null; i++) {
            inputQueueUrl = queues.findQueueUrl(run.names().input()).orElse(null);
            if (inputQueueUrl == null) {
                Thread.sleep(1000);
            }
        }
        Received got = null;
        while (got == null) {
            Optional<Received> received = queues.receive(inputQueueUrl, NewTask.class, Terminate.class);
            if (received.isPresent() && received.get().message() instanceof NewTask) {
                got = received.get();
            }
        }
        NewTask task = (NewTask) got.message();
        assertEquals(taskId, task.taskId());
        assertEquals(5, task.workerFilesN());
        assertEquals(2, task.managerClientsN());
        // The input file in S3 is the local file, byte for byte.
        byte[] stored = run.storage().readBytes(task.inputFile()).orElseThrow();
        assertTrue(Arrays.equals(Files.readAllBytes(input), stored), "the input file in S3 differs from the local file");

        String folder = "tasks/" + taskId + "/";
        for (int n = 1; n <= 3; n++) {
            put(folder + "text-" + n, (HEBREW + " " + n).getBytes(StandardCharsets.UTF_8));
        }
        String summaryKey = folder + "summary-file";
        put(summaryKey, summary.apply(folder));
        queues.send(task.responseQueueUrl(), new Done(taskId, new S3Location(run.bucket(), summaryKey)));
        queues.delete(inputQueueUrl, got.receiptHandle());
    }

    private void put(String key, byte[] bytes) {
        run.s3().putObject(r -> r.bucket(run.bucket()).key(key), RequestBody.fromBytes(bytes));
    }

    private static byte[] goodSummary(String folder, String bucket) {
        SummaryLineCodec codec = new SummaryLineCodec();
        String text = "";
        for (int n = 1; n <= 3; n++) {
            text += codec.encode(SummaryLine.success(n, "http://x/" + n + ".png",
                    new S3Location(bucket, folder + "text-" + n))) + "\n";
        }
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private int runClient() throws Exception {
        LocalAppArguments args = LocalAppArguments.parse(
                new String[] {input.toString(), output.toString(), "2", "5", "terminate"});
        AtomicReference<Integer> status = new AtomicReference<>();
        Assertions.assertTimeoutPreemptively(Duration.ofMinutes(3), () -> status.set(
                new TaskRun(args, aws, TestEc2.neverLaunching(new dsp.ocr.common.FakeS3(), run.bucket()), taskId, Sleeper.THREAD, err, RunLog.SLF4J).run()));
        Throwable manager = managerFailure.get();
        if (manager != null) {
            throw new AssertionError("the manager thread failed", manager);
        }
        return status.get();
    }

    private long objectsOfTheTask() {
        return run.s3().listObjectsV2(ListObjectsV2Request.builder()
                .bucket(run.bucket()).prefix("tasks/" + taskId + "/").build()).keyCount();
    }

    private Terminate terminateInInputQueue() {
        String url = run.queues().findQueueUrl(run.names().input()).orElseThrow();
        Received received = run.queues().receive(url, Terminate.class).orElseThrow();
        run.queues().delete(url, received.receiptHandle());
        return (Terminate) received.message();
    }

    @Test
    void aSuccessfulRunWithTerminate() throws Exception {
        startManager(folder -> goodSummary(folder, run.bucket()));
        assertEquals(0, runClient());
        assertEquals("", err());
        String html = Files.readString(output, StandardCharsets.UTF_8);
        assertTrue(html.contains("<p><img src=\"http://x/1.png\"><br>" + HEBREW + " 1</p>"), html);
        assertTrue(html.contains(HEBREW + " 3"), html);
        assertEquals(0, objectsOfTheTask());
        assertTrue(run.queues().findQueueUrl(run.names().response(taskId)).isEmpty(),
                "the response queue still exists");
        assertEquals(new Terminate(taskId), terminateInInputQueue());
    }

    @Test
    void aBrokenSummaryFileLeavesEverythingForDebuggingAndStillSendsTerminate() throws Exception {
        startManager(folder -> {
            String first = new String(goodSummary(folder, run.bucket()), StandardCharsets.UTF_8).split("\n")[0];
            return (first + "\nnot json\n").getBytes(StandardCharsets.UTF_8);
        });
        assertEquals(1, runClient());
        assertTrue(err().contains("summary file line 2"), err());
        assertFalse(Files.exists(output));
        assertTrue(run.queues().findQueueUrl(run.names().response(taskId)).isPresent());
        assertTrue(objectsOfTheTask() > 0);
        // The done message is received again after its visibility timeout of 30 seconds.
        String url = run.queues().findQueueUrl(run.names().response(taskId)).orElseThrow();
        Received again = null;
        for (int i = 0; i < 4 && again == null; i++) {
            again = run.queues().receive(url, Done.class).orElse(null);
        }
        assertTrue(again != null, "the done message was not left in the response queue");
        assertEquals(new Terminate(taskId), terminateInInputQueue());
        assertNull(managerFailure.get());
    }
}
