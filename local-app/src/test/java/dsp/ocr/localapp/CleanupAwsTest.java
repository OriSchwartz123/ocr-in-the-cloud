package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.AwsTestRun;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Ec2TestRun;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.Queues;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsLoader;
import dsp.ocr.common.Storage;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Tasks 4.1 and 4.2 of cleanup-script, against the real AWS: the cleanup always runs with the scope of one test run (its
 * queue prefix, its buckets, its tag), never with the system's names (safety rule 4; {@link TestCleanupScope} refuses a
 * scope that could match the real system). Run only on request, with the student's approval.
 */
@Tag("aws")
class CleanupAwsTest {
    private static final Duration WAIT_FOR_TERMINATION = Duration.ofMinutes(5);

    private final List<String> output = new ArrayList<>();

    private final CleanupRun.Console console = new CleanupRun.Console() {
        @Override
        public void print(String line) {
            output.add(line);
            System.out.println("CleanupAwsTest: " + line);
        }

        @Override
        public Optional<String> readLine() {
            return Optional.empty();   // the tests confirm in advance; a question would refuse
        }
    };

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 4.1: queues, a bucket with objects, and a second bucket, all of one run; no EC2 instance. */
    @Test
    void theCleanupDeletesTheQueuesTheObjectsAndTheTestBucketOfOneRunAndKeepsItsBucket() throws Exception {
        Path settingsFile = Path.of(System.getProperty("settings.file"));
        Settings settings = SettingsLoader.fromFile(settingsFile);
        try (AwsTestRun run = AwsTestRun.create();
             Ec2Client ec2 = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE)) {
            Storage storage = run.storage();
            String bucket = run.createBucket();   // plays the bucket of the settings
            String extra = bucket + "-extra";     // plays a test bucket left by a run
            storage.createBucketIfMissing(extra, run.region());
            for (String key : List.of("tasks/t1/input.txt", "tasks/t1/texts/1.txt", "jars/manager.jar", "logs/worker-i-1.log")) {
                storage.uploadText(new S3Location(bucket, key), "x");
            }
            storage.uploadText(new S3Location(extra, "tasks/a/b"), "x");
            String worker = run.createWorkerQueue();
            String results = run.createResultsQueue();

            CleanupRun.Scope scope = TestCleanupScope.forRun(AwsTestRun.PREFIX + run.runId(), run.runId(), bucket, extra);
            int status;
            try {
                status = new CleanupRun(List.of(new CleanupRun.Region(run.region(), new Instances(ec2), run.queues())),
                        storage, scope, console, CleanupAwsTest::pause).run(true);
            } finally {
                // The test bucket is not recorded by AwsTestRun: delete it here if the cleanup did not, also when the test fails.
                if (storage.bucketExists(extra)) {
                    storage.deleteAllObjects(extra);
                    storage.deleteBucket(extra);
                }
            }
            String text = String.join("\n", output);
            assertTrue(text.contains(worker.substring(worker.lastIndexOf('/') + 1)), text);
            assertTrue(text.contains(results.substring(results.lastIndexOf('/') + 1)), text);
            assertEquals(0, status, text);
            assertTrue(text.contains("Nothing of the system is left."), text);
            assertTrue(storage.bucketExists(bucket), "the bucket of the settings stays");
            assertTrue(storage.keys(bucket, "").isEmpty(), "and is empty");
            assertFalse(storage.bucketExists(extra), "the test bucket is gone");
            assertTrue(run.queues().urlsWithPrefix(AwsTestRun.PREFIX + run.runId()).isEmpty());
        }
    }

    /** 4.2: one instance of one run, terminated by the cleanup, which waits until it is terminated. At most 1 instance. */
    @Test
    void theCleanupTerminatesOneInstanceOfTheRunAndWaitsForTerminated() throws Exception {
        Path settingsFile = Path.of(System.getProperty("settings.file"));
        Settings fromFile = SettingsLoader.fromFile(settingsFile);
        Settings settings = new Settings(fromFile.awsRegion(), fromFile.s3Bucket(), fromFile.amiId(),
                fromFile.managerInstanceType(), fromFile.workerInstanceType(), 4);
        String runId = "cl-" + UUID.randomUUID().toString().substring(0, 8);
        try (Ec2TestRun run = Ec2TestRun.create(runId);
             Ec2Client ec2 = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE);
             SqsClient sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             software.amazon.awssdk.services.s3.S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE)) {
            Instances instances = new Instances(ec2);
            run.checkBeforeLaunch(1);   // rule 1: at most 1 instance of the test in the region, and nothing else running
            Map<String, String> tags = new LinkedHashMap<>();
            tags.put(Instances.ROLE, Instances.ROLE_WORKER);
            tags.put(Instances.NAME, "dsp-ocr-cleanup-test");
            String id = new Launcher(ec2, instances, settings, run.tags())
                    .launch(settings.workerInstanceType(), Launcher.CreditMode.STANDARD, tags, "#!/bin/bash\nsleep 600\n");
            System.out.println("CleanupAwsTest: launched " + id + " with the tag " + run.tags());

            // The scope of the run: the instance by the run's tag; queues and buckets of names that no object has.
            String unused = AwsTestRun.PREFIX + runId;
            CleanupRun.Scope scope = TestCleanupScope.forRun(unused, runId, unused, unused + "-extra");
            long start = System.nanoTime();
            int status = new CleanupRun(List.of(new CleanupRun.Region(settings.awsRegion(), instances, new Queues(sqs))),
                    new Storage(s3), scope, console, CleanupAwsTest::pause).run(true);
            long seconds = Duration.ofNanos(System.nanoTime() - start).toSeconds();
            String text = String.join("\n", output);
            System.out.println("CleanupAwsTest: the cleanup took " + seconds + " seconds, status " + status);
            assertEquals(0, status, text);
            assertTrue(text.contains("Terminating in " + settings.awsRegion() + ": " + id), text);
            assertTrue(text.contains("Every instance is terminated."), text);
            Instances.Found found = instances.byId(id).orElseThrow();
            assertEquals("terminated", found.state(), "the cleanup returned only after the instance was terminated");
            assertTrue(seconds < WAIT_FOR_TERMINATION.toSeconds());
        }   // Ec2TestRun.close(): terminates anything left of the run, and checks both regions
    }
}
