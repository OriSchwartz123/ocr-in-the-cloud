package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsTestRun;
import dsp.ocr.common.Done;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.Log;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.OcrResult;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Received;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsLoader;
import dsp.ocr.common.Storage;
import dsp.ocr.common.SummaryLine;
import dsp.ocr.common.SummaryLineCodec;
import dsp.ocr.common.Terminate;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * The manager against the real SQS and S3 (design D17), only with {@code mvnw -Paws-tests verify}. The manager runs in
 * the test's process with {@code credentials=profile}; the test plays the client and the worker. The queue names, the
 * bucket and every object have the prefix of the run, and {@link AwsTestRun#close()} deletes them, also when a test
 * fails; the leftovers check (a separate run) then looks for anything with the prefix. No call to EC2.
 */
@Tag("aws")
class ManagerAwsTest {
    private final UUID managerId = UUID.randomUUID();
    private final List<String> infos = new CopyOnWriteArrayList<>();
    private final AtomicInteger status = new AtomicInteger(Integer.MIN_VALUE);

    private AwsTestRun run;
    private Settings settings;
    private Queues queues;
    private Storage storage;
    private String inputQueue;
    private Thread managerThread;

    @BeforeEach
    void setUp() {
        run = AwsTestRun.create();
        queues = run.queues();
        storage = run.storage();
        settings = SettingsLoader.fromFile(Path.of(System.getProperty("settings.file")));
        run.createBucket();
        inputQueue = run.createInputQueue();
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        if (managerThread != null && managerThread.isAlive()) {
            // The way a manager ends on a failure that will not change: its results queue is gone.
            queues.findQueueUrl(run.names().results(managerId)).ifPresent(queues::deleteQueue);
            managerThread.join(60_000);
        }
        run.close();
    }

    /** The production environment of the manager, with the names of the run and a log that also keeps the lines. */
    private Manager.Environment environment() {
        Manager.Environment production = Manager.Environment.production();
        Log keeping = new Log() {
            @Override
            public void info(String message) {
                infos.add(message);
                production.log().info(message);
            }

            @Override
            public void warn(String message) {
                production.log().warn(message);
            }

            @Override
            public void error(String message) {
                production.log().error(message);
            }

            @Override
            public void error(String message, Throwable cause) {
                production.log().error(message, cause);
            }
        };
        return new Manager.Environment(production.credentialsCheck(), production.sqsFactory(), production.s3Factory(),
                production.ec2Factory(), production.metadata(), run.names(), () -> managerId, LaunchTime.startOfTheProcess(),
                production.clock(), production.sleeper(), keeping, production.extendInterval(),
                production.visibilityTimeoutSeconds(), production.retryDelay(), production.heartbeatInterval(),
                production.scalingInterval(), production.noClientsTime());
    }

    private void startManager(int managerClientsN) {
        List<String> args = new ArrayList<>();
        settings.toMap().forEach((key, value) -> args.add(key + "=" + (key.equals(Settings.KEY_BUCKET) ? run.bucket() : value)));
        args.add("manager.clients.n=" + managerClientsN);
        args.add("worker.files.n=5");
        args.add("credentials=profile");
        // This test runs the manager on the student's computer: no tags, no heartbeat, no scaling, no call to EC2 (0022).
        args.add("environment=local");
        Manager.Environment environment = environment();
        managerThread = new Thread(() -> status.set(Manager.run(args.toArray(new String[0]), System.err, environment)), "manager-main");
        managerThread.setDaemon(true);
        managerThread.start();
    }

    private String awaitQueue(String name) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < deadline) {
            Optional<String> url = queues.findQueueUrl(name);
            if (url.isPresent()) {
                return url.get();
            }
            Thread.sleep(500);
        }
        throw new AssertionError("the queue " + name + " did not appear within 60 seconds");
    }

    /** True when no queue of the name can be found any more; looks every 5 seconds, for up to 90 seconds. */
    private boolean awaitQueueGone(String name) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (System.nanoTime() < deadline) {
            if (queues.findQueueUrl(name).isEmpty()) {
                return true;
            }
            Thread.sleep(5_000);
        }
        return false;
    }

    private S3Location inputOf(UUID taskId) {
        return new S3Location(run.bucket(), "tasks/" + taskId + "/input.txt");
    }

    /** The client's side: the input file, the response queue and the new task message. */
    private String sendTask(UUID taskId, String content) {
        storage.uploadText(inputOf(taskId), content);
        String response = run.createResponseQueue(taskId);
        queues.send(inputQueue, new NewTask(taskId, inputOf(taskId), response, 5, 1));
        return response;
    }

    /** The worker's side: takes the given number of image tasks, uploads a text for each, sends the result, deletes the message. */
    private List<ImageTask> playWorker(int expected) throws InterruptedException {
        String workerQueue = awaitQueue(run.names().worker(managerId));
        String resultsQueue = awaitQueue(run.names().results(managerId));
        List<ImageTask> tasks = new ArrayList<>();
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (tasks.size() < expected && System.nanoTime() < deadline) {
            Optional<Received> received = queues.receive(workerQueue, ImageTask.class);
            if (received.isEmpty()) {
                continue;
            }
            ImageTask task = (ImageTask) received.get().message();
            S3Location text = new S3Location(run.bucket(), "tasks/" + task.taskId() + "/texts/" + task.lineNumber() + ".txt");
            storage.uploadText(text, "text of line " + task.lineNumber());
            queues.send(resultsQueue, OcrResult.success(task.taskId(), task.lineNumber(), task.link(), text));
            queues.delete(workerQueue, received.get().receiptHandle());
            tasks.add(task);
        }
        assertEquals(expected, tasks.size(), "image tasks received from the worker queue");
        return tasks;
    }

    private Done awaitDone(String responseQueue) {
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (System.nanoTime() < deadline) {
            Optional<Received> received = queues.receive(responseQueue, Done.class);
            if (received.isPresent()) {
                queues.delete(responseQueue, received.get().receiptHandle());
                return (Done) received.get().message();
            }
        }
        throw new AssertionError("no done message within 120 seconds");
    }

    private int count(String url, QueueAttributeName name) {
        return Integer.parseInt(run.sqs().getQueueAttributes(r -> r.queueUrl(url).attributeNames(name)).attributes().get(name));
    }

    /** True when the queue has no message, visible or in flight; the counts are approximate, so it waits for 0 twice. */
    private boolean awaitEmpty(String url) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        int zeros = 0;
        while (System.nanoTime() < deadline) {
            boolean empty = count(url, QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES) == 0
                    && count(url, QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE) == 0;
            zeros = empty ? zeros + 1 : 0;
            if (zeros >= 2) {
                return true;
            }
            Thread.sleep(2_000);
        }
        return false;
    }

    private int awaitEnd() throws InterruptedException {
        managerThread.join(90_000);
        assertFalse(managerThread.isAlive(), "Manager.run did not return within 90 seconds");
        return status.get();
    }

    /** manager-core, task 6.1: one task end to end on the real SQS and S3, then a terminate. */
    @Test
    void oneTaskEndToEndThenTerminate() throws Exception {
        UUID taskId = UUID.randomUUID();
        startManager(1);
        String response = sendTask(taskId, "http://example.com/1.png\nhttp://example.com/2.png\n\nhttp://example.com/4.png\n");

        List<ImageTask> imageTasks = playWorker(3);
        Done done = awaitDone(response);

        assertEquals(List.of(1, 2, 4), imageTasks.stream().map(ImageTask::lineNumber).sorted().toList());
        assertNotNull(done.summaryFile());
        assertEquals(new S3Location(run.bucket(), "tasks/" + taskId + "/summary.jsonl"), done.summaryFile());
        String summary = new String(storage.readBytes(done.summaryFile()).orElseThrow(), StandardCharsets.UTF_8);
        SummaryLineCodec codec = new SummaryLineCodec();
        List<SummaryLine> lines = summary.lines().map(codec::decode).toList();
        assertEquals(List.of(1, 2, 4), lines.stream().map(SummaryLine::lineNumber).toList());
        assertTrue(lines.stream().allMatch(SummaryLine::success));
        assertTrue(awaitEmpty(inputQueue), "the task message is deleted from the shared input queue");

        // A terminate sent after the launch: the manager finishes (no task is active) and deletes its two queues.
        queues.send(inputQueue, new Terminate(taskId));
        assertEquals(0, awaitEnd());
        // SQS can return a queue for up to 60 seconds after it was deleted, so the test waits for it to disappear.
        assertTrue(awaitQueueGone(run.names().worker(managerId)), "the worker queue is deleted");
        assertTrue(awaitQueueGone(run.names().results(managerId)), "the results queue is deleted");
        assertTrue(queues.findQueueUrl(run.names().input()).isPresent(), "the shared input queue is not deleted by a manager");
        assertTrue(awaitEmpty(inputQueue), "the terminate message is deleted");
    }

    /**
     * manager-core, task 6.2: a terminate sent 3 seconds before the manager starts is deleted and ignored, by the send
     * time of SQS against the computer's clock at the start; the manager then serves a task. The two times are printed.
     */
    @Test
    void aTerminateSentBeforeTheManagerStartsIsIgnoredAndTheManagerThenServesATask() throws Exception {
        UUID oldClient = UUID.randomUUID();
        queues.send(inputQueue, new Terminate(oldClient));
        Thread.sleep(3_000);

        startManager(1);
        long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        while (infos.stream().noneMatch(l -> l.contains("deleted and ignored")) && System.nanoTime() < deadline) {
            Thread.sleep(500);
        }
        String ignored = infos.stream().filter(l -> l.contains("deleted and ignored")).findFirst()
                .orElseThrow(() -> new AssertionError("the terminate was not ignored within 90 seconds; log: " + infos));
        System.out.println("ManagerAwsTest: " + ignored);
        assertTrue(managerThread.isAlive(), "the manager goes on after it ignored the terminate");
        assertTrue(awaitEmpty(inputQueue), "the old terminate message is deleted");

        UUID taskId = UUID.randomUUID();
        String response = sendTask(taskId, "http://example.com/1.png\n");
        playWorker(1);
        assertEquals(taskId, awaitDone(response).taskId());

        queues.send(inputQueue, new Terminate(taskId));
        assertEquals(0, awaitEnd());
    }
}
