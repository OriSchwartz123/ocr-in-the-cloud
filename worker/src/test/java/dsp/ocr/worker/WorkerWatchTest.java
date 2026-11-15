package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.ImageTask;
import dsp.ocr.common.Instances;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;

/**
 * Tasks 3.2 and 3.3 of scaling-and-lifecycle (0008, 0021): {@code Worker.run} on EC2 watches its manager's instance, and a
 * dead manager ends it at once: its manager's two queues deleted, nothing in S3, no result for the image in hand, status 1.
 * Everything on the fakes, with a watch every 10 milliseconds.
 */
class WorkerWatchTest {
    private static final UUID TASK = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static TestServer server;

    @TempDir
    Path folder;

    private TestEnvironment env;
    private String manager;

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
        manager = env.ec2.add("running", Map.of(Instances.ROLE, "manager", Instances.HEARTBEAT, "t0"));
        env.managerInstance = manager;
    }

    /** A manager that is alive: its heartbeat changes at every read, as the real one does every 30 seconds. */
    private Thread liveHeartbeat() {
        Thread thread = new Thread(() -> {
            int n = 0;
            while (!Thread.currentThread().isInterrupted()) {
                new Instances(env.ec2).tag(manager, Map.of(Instances.HEARTBEAT, "t" + (n++)));
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "test-heartbeat");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    @Test
    void aWorkerOnEc2UsesTheEc2ClientAndWatchesItsManagerByItsInstanceId() throws Exception {
        Thread heartbeat = liveHeartbeat();
        TestEnvironment.Running running = env.new Running();
        TestEnvironment.waitUntil(() -> env.ec2.describeRequests.size() >= 3);
        assertEquals(1, env.ec2ClientsCreated.get());
        assertTrue(env.ec2.describeRequests.stream().allMatch(r -> r.instanceIds().equals(java.util.List.of(manager))));
        heartbeat.interrupt();
        env.ec2.setState(manager, "terminated");
        assertEquals(1, running.await());
    }

    @Test
    void aDeadManagerEndsTheWorkerAtOnceAndDeletesItsTwoQueuesAndNothingInS3() {
        env.s3.put(TestEnvironment.BUCKET, "tasks/" + TASK + "/input.txt", new byte[] {1});
        env.s3.put(TestEnvironment.BUCKET, "tasks/" + TASK + "/texts/1.txt", new byte[] {2});
        TestEnvironment.Running running = env.new Running();
        TestEnvironment.waitUntil(() -> env.sqs.receiveRequests.size() > 0);

        env.ec2.setState(manager, "terminated");

        assertEquals(1, running.await());
        assertFalse(env.sqs.queueExists(env.workerQueue));
        assertFalse(env.sqs.queueExists(env.resultsQueue));
        assertEquals(java.util.List.of("tasks/" + TASK + "/input.txt", "tasks/" + TASK + "/texts/1.txt"),
                env.s3.keys(TestEnvironment.BUCKET));
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("manager") && l.contains("terminated")), env.log.errors.toString());
    }

    @Test
    void aManagerWhoseHeartbeatStopsIsDeadAfterThreeReadsWithNoChange() {
        TestEnvironment.Running running = env.new Running();
        assertEquals(1, running.await()); // nothing writes the heartbeat: the value "t0" never changes
        assertFalse(env.sqs.queueExists(env.workerQueue));
        assertTrue(env.ec2.describeRequests.size() >= 4, "the first read sets the value, three more find no change");
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("did not change")), env.log.errors.toString());
    }

    @Test
    void aLiveManagerKeepsTheWorkerRunningAndItsQueuesAlone() throws Exception {
        Thread heartbeat = liveHeartbeat();
        TestEnvironment.Running running = env.new Running();
        TestEnvironment.waitUntil(() -> env.ec2.describeRequests.size() >= 20);
        assertTrue(running.thread.isAlive());
        assertTrue(env.sqs.queueExists(env.workerQueue));
        assertTrue(env.sqs.queueExists(env.resultsQueue));
        heartbeat.interrupt();
        env.ec2.setState(manager, "terminated");
        assertEquals(1, running.await());
    }

    @Test
    void theImageInHandGetsNoResultWhenTheManagerDies() throws Exception {
        CountDownLatch inOcr = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        env.engineFactory = tessdata -> new FakeEngine(image -> {
            inOcr.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "TEXT";
        });
        Thread heartbeat = liveHeartbeat();
        env.queues.send(env.workerQueue, new ImageTask(TASK, 1, server.url("/image.png")));
        TestEnvironment.Running running = env.new Running();
        assertTrue(inOcr.await(15, java.util.concurrent.TimeUnit.SECONDS));

        heartbeat.interrupt();
        env.ec2.setState(manager, "terminated");
        TestEnvironment.waitUntil(() -> !env.sqs.queueExists(env.workerQueue));
        release.countDown(); // the OCR "finishes" after the worker has been told to stop
        assertEquals(1, running.await());

        assertEquals(0, env.s3.keys(TestEnvironment.BUCKET).size(), "no text was uploaded");
        assertTrue(env.sqs.sendRequests.stream().noneMatch(r -> r.queueUrl().equals(env.resultsQueue)),
                "no result was sent for the image in hand");
    }

    @Test
    void queuesThatAreAlreadyDeletedAreIgnored() {
        env.sqs.deleteQueue(r -> r.queueUrl(env.resultsQueue)); // as if another worker had deleted it first
        env.ec2.setState(manager, "terminated");
        // The worker queue still exists, so the worker starts; its first round finds the manager dead.
        assertEquals(1, env.new Running().await());
        assertFalse(env.sqs.queueExists(env.workerQueue));
        assertFalse(env.log.errors.stream().anyMatch(l -> l.contains("deleting")), env.log.errors.toString());
    }

    @Test
    void whenTheWorkerQueueIsAlreadyGoneTheWorkerStillEndsWithStatus1() {
        env.sqs.deleteQueue(r -> r.queueUrl(env.workerQueue));
        assertEquals(1, env.new Running().await());
    }

    @Test
    void anFailedReadOfTheManagerIsLoggedAndTheWorkerGoesOn() throws Exception {
        env.ec2.failNext("describeInstances", software.amazon.awssdk.services.ec2.model.Ec2Exception.builder().message("server error").build());
        Thread heartbeat = liveHeartbeat();
        TestEnvironment.Running running = env.new Running();
        TestEnvironment.waitUntil(() -> env.ec2.describeRequests.size() >= 5);
        assertTrue(running.thread.isAlive());
        assertTrue(env.sqs.queueExists(env.workerQueue));
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("watch")), env.log.errors.toString());
        heartbeat.interrupt();
        env.ec2.setState(manager, "terminated");
        assertEquals(1, running.await());
    }

    @Test
    void ec2RefusingTheReadStopsTheWorkerWithStatus1AndTheLogSaysSo() {
        AwsServiceException refused = (AwsServiceException) AwsServiceException.builder().message("not authorized")
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("UnauthorizedOperation").build()).build();
        env.ec2.failNext("describeInstances", refused);
        TestEnvironment.Running running = env.new Running();

        assertEquals(1, running.await());

        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("refuses")), env.log.errors.toString());
        // A refusal is not a dead manager: its queues are not deleted.
        assertTrue(env.sqs.queueExists(env.workerQueue));
        assertTrue(env.sqs.queueExists(env.resultsQueue));
    }

    @Test
    void aLocalWorkerMakesNoCallToEc2AndCreatesNoEc2Client() {
        env.managerInstance = null; // environment=local
        TestEnvironment.Running running = env.new Running();
        TestEnvironment.waitUntil(() -> env.sqs.receiveRequests.size() > 3);
        assertEquals(0, env.ec2ClientsCreated.get());
        assertEquals(0, env.ec2.describeRequests.size());
        assertEquals(1, running.endByDeletingTheWorkerQueue());
        assertEquals(0, env.ec2.describeRequests.size());
    }

    @Test
    void theWatchIsStartedAfterTheEnginesAndNeverBeforeTheCredentialsCheck() {
        AtomicInteger checks = new AtomicInteger();
        env.credentialsCheck = source -> checks.incrementAndGet();
        env.ec2.setState(manager, "terminated");
        assertEquals(1, env.new Running().await());
        assertEquals(1, checks.get());
        assertEquals(2, env.enginesCreated.get());
    }
}
