package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsFailures;
import dsp.ocr.common.MissingCredentialsException;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/** The arguments, the startup (design D2) and the launch time of {@code Manager.run}, on the fakes (tasks 4.3 and 4.4). */
class ManagerTest {
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    private final ManagerTestEnvironment env = new ManagerTestEnvironment();
    private ManagerTestEnvironment.Running running;

    @AfterEach
    void endTheManager() {
        if (running != null && !running.ended()) {
            // The quickest end: the results queue is gone, which is a failure that will not change (0022).
            try {
                env.sqs.deleteQueue(r -> r.queueUrl(env.resultsQueue));
            } catch (RuntimeException ignored) {
                // already gone
            }
            running.await();
        }
    }

    @Test
    void noArgumentsFailsAndNamesAMissingKey() {
        assertEquals(1, Manager.run(new String[0], err));
        assertTrue(errBytes.toString(StandardCharsets.UTF_8).contains("aws.region"));
    }

    @Test
    void workerOnlyArgumentIsRejectedByName() {
        String[] args = {"aws.region=us-east-1", "s3.bucket=b", "ami.id=ami-1", "manager.instance.type=t3.small",
                "worker.instance.type=t3.medium", "instances.global.cap=9", "ocr.tessdata=/opt/tessdata"};
        assertEquals(1, Manager.run(args, err));
        assertTrue(errBytes.toString(StandardCharsets.UTF_8).contains("ocr.tessdata"));
    }

    @Test
    void aSettingsErrorMakesNoCredentialsCheckAndNoCall() {
        assertEquals(1, Manager.run(new String[0], env.err, env.environment()));

        assertEquals(0, env.credentialChecks.get());
        assertEquals(0, env.clientsCreated.get());
        assertTrue(env.errText().contains("Settings error"), env.errText());
    }

    @Test
    void aFailedCredentialsCheckMakesNoCallAndNamesTheSource() {
        env.credentialsCheck = source -> {
            throw new MissingCredentialsException("no AWS credentials were found in the credentials file for the profile 'default'", null);
        };

        assertEquals(1, Manager.run(env.arguments(2), env.err, env.environment()));

        assertEquals(0, env.clientsCreated.get());
        assertTrue(env.sqs.createRequests.isEmpty(), "no queue is created");
        assertTrue(env.errText().contains("credentials=profile"), env.errText());
        assertTrue(env.errText().contains("default"), env.errText());
    }

    @Test
    void startupCreatesTheThreeQueuesWithTheNamesOfTheManagerIdAndTheirVisibilityTimeouts() {
        running = env.new Running(2);
        ManagerTestEnvironment.waitUntil(() -> env.sqs.createRequests.size() >= 3);

        var requests = env.sqs.createRequests;
        assertEquals("dsp-ocr-test-m1-input", requests.get(0).queueName());
        assertEquals("60", requests.get(0).attributes().get(QueueAttributeName.VISIBILITY_TIMEOUT));
        assertEquals("dsp-ocr-test-m1-worker-" + ManagerTestEnvironment.MANAGER_ID, requests.get(1).queueName());
        assertEquals("60", requests.get(1).attributes().get(QueueAttributeName.VISIBILITY_TIMEOUT));
        assertEquals("dsp-ocr-test-m1-results-" + ManagerTestEnvironment.MANAGER_ID, requests.get(2).queueName());
        assertTrue(requests.get(2).attributes().isEmpty(), "the results queue has the default visibility timeout");
        assertEquals(1, env.credentialChecks.get());
        env.prepareQueues(); // idempotent: gives this test the URLs
    }

    @Test
    void aFailureWhileCreatingAQueueExitsWithStatus1() {
        env.sqs.failNext("createQueue", AwsFailures.network());

        assertEquals(1, Manager.run(env.arguments(2), env.err, env.environment()));

        assertTrue(env.errText().contains("creating the queues"), env.errText());
    }

    @Test
    void theStartupLogHasTheManagerIdTheThreeUrlsTheNsAndTheLaunchTimeAndNoKey() {
        running = env.new Running(2);
        ManagerTestEnvironment.waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("started at")));
        env.prepareQueues();

        String line = env.log.infos.stream().filter(l -> l.contains("started at")).findFirst().orElseThrow();
        assertTrue(line.contains(ManagerTestEnvironment.MANAGER_ID.toString()), line);
        assertTrue(line.contains(env.inputQueue), line);
        assertTrue(line.contains(env.workerQueue), line);
        assertTrue(line.contains(env.resultsQueue), line);
        assertTrue(line.contains("manager-clients-n 2") && line.contains("worker-files-n 5"), line);
        assertTrue(line.contains(ManagerTestEnvironment.LAUNCH.toString()), line);
        assertFalse(env.log.all().contains("AKIA"));
    }

    @Test
    void noMessageIsSentToAnyQueueToGetTheLaunchTime() {
        running = env.new Running(2);
        ManagerTestEnvironment.waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("started at")));
        env.prepareQueues();
        ManagerTestEnvironment.pause(100);

        assertTrue(env.sqs.sendRequests.isEmpty(), "the manager sends nothing at startup");
    }

    // ---- Task 4.2 of ec2-deployment: the instance ID and the launch time on EC2, and nothing of it on a local computer

    @Test
    void onEc2TheLogNamesTheInstanceIdAndTheLaunchTimeOfThatInstanceInEc2() {
        env.ec2.setClock(java.time.Clock.fixed(Instant.parse("2026-11-14T09:00:00Z"), java.time.ZoneOffset.UTC));
        env.instanceId = env.ec2.add("running", java.util.Map.of());
        env.prepareQueues();
        running = env.new Running(true, 2);
        ManagerTestEnvironment.waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("started at")));

        String line = env.log.infos.stream().filter(l -> l.contains("started at")).findFirst().orElseThrow();
        assertTrue(line.contains(env.instanceId), line);
        assertTrue(line.contains("2026-11-14T09:00:00Z"), line);
        assertFalse(line.contains(ManagerTestEnvironment.LAUNCH.toString()), "not the launch time of the test's local source: " + line);
    }

    @Test
    void aLocalManagerMakesNoCallToEc2AndNoCallToTheMetadataServiceAndStartsNoPeriodicThread() {
        env.metadataFailure = new IllegalStateException("the metadata service must not be called");
        env.prepareQueues();
        running = env.new Running(2);
        ManagerTestEnvironment.waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("started at")));

        String line = env.log.infos.stream().filter(l -> l.contains("started at")).findFirst().orElseThrow();
        assertTrue(line.contains(ManagerTestEnvironment.LAUNCH.toString()), "the start of the process: " + line);
        assertFalse(line.contains("on the instance"), line);
        assertEquals(2, env.clientsCreated.get(), "an SQS client and an S3 client, and no EC2 client");
        assertTrue(env.ec2.describeRequests.isEmpty());
        assertTrue(env.ec2.tagRequests.isEmpty());
        assertTrue(env.ec2.runRequests.isEmpty());
        assertFalse(Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().startsWith("periodic-")),
                "no heartbeat thread and no scaling thread");
    }

    @Test
    void aFailureOfTheMetadataServiceExitsWithStatus1BeforeAnyQueueOrThread() {
        env.metadataFailure = new IllegalStateException("no metadata service here");

        assertEquals(1, Manager.run(env.ec2Arguments(2), env.err, env.environment()));

        assertTrue(env.errText().contains("instance ID"), env.errText());
        assertTrue(env.sqs.createRequests.isEmpty(), "no queue is created");
        assertTrue(env.ec2.tagRequests.isEmpty());
    }

    @Test
    void aFailureToReadTheLaunchTimeExitsWithStatus1BeforeAnyQueueOrThread() {
        env.instanceId = "i-doesnotexist00001"; // the fake EC2 has no such instance

        assertEquals(1, Manager.run(env.ec2Arguments(2), env.err, env.environment()));

        assertTrue(env.errText().contains("launch time"), env.errText());
        assertTrue(env.sqs.createRequests.isEmpty(), "no queue is created");
        assertTrue(env.ec2.tagRequests.isEmpty());
    }

    @Test
    void theLaunchTimeOfTheProductIsTheStartOfTheProcessAndStaysTheSame() throws InterruptedException {
        Instant before = Instant.now();
        LaunchTime launchTime = LaunchTime.startOfTheProcess();
        Instant after = Instant.now();
        Thread.sleep(20);

        assertFalse(launchTime.get().isBefore(before));
        assertFalse(launchTime.get().isAfter(after));
        assertEquals(launchTime.get(), launchTime.get());
    }

    @Test
    void aThreadThatDoesNotEndIsAnErrorAfterAFailureAndOnlyInformationAfterAShutdown() throws InterruptedException {
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        Thread stuck = new Thread(() -> {
            while (release.getCount() > 0) {
                try {
                    release.await(); // ignores nothing, but the test never interrupts it: it stands for a long poll
                } catch (InterruptedException ignored) {
                    // an interrupt does not wake a long poll of the SDK: this thread goes on waiting
                }
            }
        }, "results");
        stuck.setDaemon(true);
        stuck.start();
        dsp.ocr.common.RecordingLog afterShutdown = new dsp.ocr.common.RecordingLog();
        dsp.ocr.common.RecordingLog afterFailure = new dsp.ocr.common.RecordingLog();

        Manager.awaitThreads(java.util.List.of(stuck), afterShutdown, false, java.time.Duration.ofMillis(50));
        Manager.awaitThreads(java.util.List.of(stuck), afterFailure, true, java.time.Duration.ofMillis(50));
        release.countDown();

        assertTrue(afterShutdown.errors.isEmpty(), afterShutdown.errors.toString());
        assertTrue(afterShutdown.infos.stream().anyMatch(l -> l.contains("did not end")), afterShutdown.infos.toString());
        assertTrue(afterFailure.errors.stream().anyMatch(l -> l.contains("did not end")), afterFailure.errors.toString());
    }

    @Test
    void theProductsEnvironmentHasTheTimesOf0007And0022() {
        assertEquals(java.time.Duration.ofSeconds(20), Manager.EXTEND_INTERVAL);
        assertEquals(60, Manager.VISIBILITY_TIMEOUT_SECONDS);
        assertEquals(java.time.Duration.ofSeconds(20), Manager.RETRY_DELAY);
        assertEquals(java.time.Duration.ofSeconds(20), InputLoop.PAUSE_AFTER_FAILED_RECEIVE);
        assertEquals(java.time.Duration.ofSeconds(20), ResultsLoop.PAUSE_AFTER_FAILED_RECEIVE);
    }
}
