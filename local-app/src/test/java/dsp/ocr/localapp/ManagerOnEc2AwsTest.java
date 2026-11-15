package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Ec2TestRun;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsLoader;
import dsp.ocr.common.Storage;
import dsp.ocr.common.Terminate;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Task 7.1 of ec2-deployment, against the real AWS: ONE manager instance, launched by the client's own step
 * ({@code TaskRun.ensureManager}: the upload of the JARs, the tags of {@code starting}, the launch), with the run's tag
 * and a global cap of 4, and no task. Then a {@code terminate} from the test.
 *
 * <p>Safety (rules 1-5 of the proposal, P1, P2): one instance in the region at any moment, refused if the region has any
 * other that is not {@code terminated}; the instance is terminated, never stopped, in {@link Ec2TestRun#close()}, also when
 * the test fails; and that ends with the leftovers check in both regions. Run it only on request, with
 * {@code mvnw.cmd -Paws-tests verify -pl local-app -Dtest=ManagerOnEc2AwsTest}, after {@code mvnw.cmd install} (the JARs
 * of {@code dist/} are the ones that the client uploads).
 */
@Tag("aws")
class ManagerOnEc2AwsTest {
    private static final Duration WAIT_FOR_START = Duration.ofMinutes(8);
    private static final Duration WAIT_FOR_END = Duration.ofMinutes(5);

    @TempDir
    Path dir;

    @Test
    void oneManagerStartsTagsItselfBeatsAndEndsOnTerminate() throws Exception {
        Path settingsFile = Path.of(System.getProperty("settings.file"));
        Settings fromFile = SettingsLoader.fromFile(settingsFile);
        // The cap of 4 is the smallest that Settings allows (design D9): the manager's per-manager worker cap is then 1.
        Settings settings = new Settings(fromFile.awsRegion(), fromFile.s3Bucket(), fromFile.amiId(),
                fromFile.managerInstanceType(), fromFile.workerInstanceType(), 4);
        Path dist = settingsFile.getParent().getParent().resolve("dist");
        String runId = "m1-" + UUID.randomUUID().toString().substring(0, 8);

        try (Ec2TestRun run = Ec2TestRun.create(runId);
             SqsClient sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE);
             Ec2Client ec2 = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE)) {
            System.out.println("ManagerOnEc2AwsTest: runId=" + runId + " ami=" + settings.amiId() + " managerType="
                    + settings.managerInstanceType() + " cap=" + settings.instancesGlobalCap());
            Instances instances = new Instances(ec2);
            Queues queues = new Queues(sqs);
            Storage storage = new Storage(s3);

            // ---- P2 and rule 1, before anything is launched
            checkBefore(sqs, instances, run);

            // ---- the client's own step launches the manager
            ClientAws aws = new ClientAws(queues, storage, QueueNames.SYSTEM, settings.s3Bucket(), settings.awsRegion());
            ClientEc2 clientEc2 = new ClientEc2(instances, new Launcher(ec2, instances, settings, run.tags()),
                    new JarUpload(storage, settings.s3Bucket(), dist), settings, Clock.systemUTC());
            LocalAppArguments args = LocalAppArguments.parse(
                    new String[] {Files.writeString(dir.resolve("unused.txt"), "http://x/1.png\n").toString(), "out.html", "2", "5"});
            ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
            TaskRun client = new TaskRun(args, aws, clientEc2, UUID.randomUUID(), Sleeper.THREAD,
                    new PrintStream(errBytes, true, StandardCharsets.UTF_8), RunLog.SLF4J);
            client.ensureManager();
            System.out.println("ManagerOnEc2AwsTest: the client's step ended; err=" + errBytes.toString(StandardCharsets.UTF_8));

            Instances.Found launched = onlyInstanceOfTheRun(instances, runId);
            String id = launched.id();
            System.out.println("ManagerOnEc2AwsTest: launched " + id + " state=" + launched.state() + " tags=" + launched.tags());
            // Right after the launch: the tags of "starting" (0002), and the run's tag.
            assertEquals("manager", launched.tags().get(Instances.ROLE));
            assertEquals("starting", launched.tags().get(Instances.STATUS));
            assertEquals("1", launched.tags().get(Instances.CLIENTS));
            assertEquals("2", launched.tags().get(Instances.CAPACITY));
            assertEquals(runId, launched.tags().get(Instances.TEST_RUN));

            // ---- once started: the tags of "The manager tags its own instance", and the standard credit mode
            waitUntil(WAIT_FOR_START, "the manager's status becomes active", () -> "active".equals(read(instances, runId, id).tags().get(Instances.STATUS)));
            var tags = read(instances, runId, id).tags();
            System.out.println("ManagerOnEc2AwsTest: the tags written by the manager: " + tags);
            assertEquals("0", tags.get(Instances.CLIENTS));
            assertEquals("2", tags.get(Instances.CAPACITY));
            assertTrue(tags.get(Instances.MANAGER_ID) != null && !tags.get(Instances.MANAGER_ID).isEmpty(), "the manager ID");
            assertEquals(runId, tags.get(Instances.TEST_RUN), "the manager did not remove the run's tag");
            String credit = ec2.describeInstanceCreditSpecifications(r -> r.instanceIds(id))
                    .instanceCreditSpecifications().get(0).cpuCredits();
            System.out.println("ManagerOnEc2AwsTest: cpuCredits=" + credit);
            assertEquals("standard", credit);

            // ---- the heartbeat changes between two reads 30 seconds apart
            String first = read(instances, runId, id).tags().get(Instances.HEARTBEAT);
            Thread.sleep(Duration.ofSeconds(35).toMillis());
            String second = read(instances, runId, id).tags().get(Instances.HEARTBEAT);
            System.out.println("ManagerOnEc2AwsTest: heartbeat " + first + " -> " + second);
            assertNotEquals(first, second, "the heartbeat changes");

            // ---- the terminate, sent after the launch (the manager has been running for a while)
            String inputQueue = queues.createInputQueue(QueueNames.SYSTEM);
            queues.send(inputQueue, new Terminate(UUID.randomUUID()));
            waitUntil(WAIT_FOR_END, "the instance becomes terminated", () -> "terminated".equals(read(instances, runId, id).state()));
            System.out.println("ManagerOnEc2AwsTest: " + id + " is terminated");

            // ---- the log that user-data kept (0024)
            String key = "logs/manager-" + id + ".log";
            String log = new String(storage.readBytes(new S3Location(settings.s3Bucket(), key)).orElseThrow(
                    () -> new AssertionError("no log at " + key)), StandardCharsets.UTF_8);
            System.out.println("ManagerOnEc2AwsTest: ===== " + key + " =====\n" + log + "===== end of the log =====");
            assertTrue(log.contains(id), "the log names the instance ID");
            assertTrue(log.contains("INSTANCE_PROFILE"), "the log names the instance profile as the source of the credentials");
            assertTrue(log.matches("(?s).*started at \\d{4}-\\d{2}-\\d{2}T[0-9:.]+Z on the instance " + id + ".*"),
                    "the log has the launch time and the instance");

            // ---- P2 after the run: nothing of the run is left in the queues and under tasks/
            checkAfter(sqs, s3, settings);
        }
    }

    /**
     * Task 7.2 (0008, the {@code manager} delta): a {@code terminate} sent right after the launch request returns, while the
     * instance is still booting, is taken as sent after the launch (its SQS send time is after the instance's
     * {@code LaunchTime}, both by the AWS clock). The manager starts, receives it, and shuts down: its two queues are deleted,
     * its log has the shutdown, and its instance ends {@code terminated}. ONE instance.
     */
    @Test
    void aTerminateSentWhileTheInstanceBootsShutsTheManagerDown() throws Exception {
        Path settingsFile = Path.of(System.getProperty("settings.file"));
        Settings fromFile = SettingsLoader.fromFile(settingsFile);
        Settings settings = new Settings(fromFile.awsRegion(), fromFile.s3Bucket(), fromFile.amiId(),
                fromFile.managerInstanceType(), fromFile.workerInstanceType(), 4);
        Path dist = settingsFile.getParent().getParent().resolve("dist");
        String runId = "m2-" + UUID.randomUUID().toString().substring(0, 8);

        try (Ec2TestRun run = Ec2TestRun.create(runId);
             SqsClient sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE);
             Ec2Client ec2 = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE)) {
            System.out.println("ManagerOnEc2AwsTest(boot): runId=" + runId + " ami=" + settings.amiId() + " cap=" + settings.instancesGlobalCap());
            Instances instances = new Instances(ec2);
            Queues queues = new Queues(sqs);
            Storage storage = new Storage(s3);
            checkBefore(sqs, instances, run);

            ClientAws aws = new ClientAws(queues, storage, QueueNames.SYSTEM, settings.s3Bucket(), settings.awsRegion());
            ClientEc2 clientEc2 = new ClientEc2(instances, new Launcher(ec2, instances, settings, run.tags()),
                    new JarUpload(storage, settings.s3Bucket(), dist), settings, Clock.systemUTC());
            LocalAppArguments args = LocalAppArguments.parse(
                    new String[] {Files.writeString(dir.resolve("unused.txt"), "http://x/1.png\n").toString(), "out.html", "2", "5"});
            TaskRun client = new TaskRun(args, aws, clientEc2, UUID.randomUUID(), Sleeper.THREAD,
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8), RunLog.SLF4J);
            client.ensureManager();

            // The terminate goes to the shared input queue at once: the client creates it as at its own startup.
            String inputQueue = queues.createInputQueue(QueueNames.SYSTEM);
            queues.send(inputQueue, new Terminate(UUID.randomUUID()));
            Instances.Found launched = onlyInstanceOfTheRun(instances, runId);
            String id = launched.id();
            System.out.println("ManagerOnEc2AwsTest(boot): launched " + id + " (" + launched.state() + "), terminate sent at once");

            waitUntil(WAIT_FOR_START.plus(WAIT_FOR_END), "the instance becomes terminated",
                    () -> "terminated".equals(read(instances, runId, id).state()));
            System.out.println("ManagerOnEc2AwsTest(boot): " + id + " is terminated");

            String key = "logs/manager-" + id + ".log";
            String log = new String(storage.readBytes(new S3Location(settings.s3Bucket(), key)).orElseThrow(
                    () -> new AssertionError("no log at " + key)), StandardCharsets.UTF_8);
            System.out.println("ManagerOnEc2AwsTest(boot): ===== " + key + " =====\n" + log + "===== end of the log =====");
            assertTrue(log.contains("after the launch at"), "the terminate was taken as sent after the launch");
            assertTrue(!log.contains("it is deleted and ignored"), "the terminate was not ignored");
            assertTrue(log.contains("the manager has shut down"), "the log has the shutdown");

            // The manager's two queues are gone, and nothing else of the run is left in the queues or under tasks/.
            checkAfter(sqs, s3, settings);
        }
    }

    // ---- P2

    private static void checkBefore(SqsClient sqs, Instances instances, Ec2TestRun run) {
        run.checkBeforeLaunch(1);
        List<Instances.Found> system = instances.system();
        if (!system.isEmpty()) {
            throw new IllegalStateException("an instance of the system exists before the run: " + system + ". Nothing was launched.");
        }
        for (String url : sqs.listQueues(r -> r.queueNamePrefix("dsp-ocr-input")).queueUrls()) {
            var attributes = sqs.getQueueAttributes(r -> r.queueUrl(url).attributeNamesWithStrings(
                    "ApproximateNumberOfMessages", "ApproximateNumberOfMessagesNotVisible")).attributesAsStrings();
            if (!"0".equals(attributes.get("ApproximateNumberOfMessages")) || !"0".equals(attributes.get("ApproximateNumberOfMessagesNotVisible"))) {
                throw new IllegalStateException("the shared input queue is not empty before the run: " + attributes + ". Nothing was launched.");
            }
        }
    }

    private static void checkAfter(SqsClient sqs, S3Client s3, Settings settings) {
        List<String> left = new ArrayList<>();
        for (String prefix : List.of("dsp-ocr-worker-", "dsp-ocr-results-", "dsp-ocr-response-")) {
            left.addAll(sqs.listQueues(r -> r.queueNamePrefix(prefix)).queueUrls());
        }
        s3.listObjectsV2(ListObjectsV2Request.builder().bucket(settings.s3Bucket()).prefix("tasks/").build())
                .contents().forEach(o -> left.add("s3://" + settings.s3Bucket() + "/" + o.key()));
        assertTrue(left.isEmpty(), "left after the run: " + left);
    }

    // ---- helpers

    private static Instances.Found onlyInstanceOfTheRun(Instances instances, String runId) {
        List<Instances.Found> found = instances.withTag(Instances.TEST_RUN, List.of(runId), false);
        assertEquals(1, found.size(), "exactly one instance carries the run's tag: " + found);
        return found.get(0);
    }

    /** Every read goes through the run's tag, with the terminated instances too, as the leftovers check does. */
    private static Instances.Found read(Instances instances, String runId, String id) {
        return instances.withTag(Instances.TEST_RUN, List.of(runId), true).stream()
                .filter(i -> i.id().equals(id)).findFirst().orElseThrow();
    }

    private static void waitUntil(Duration limit, String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + limit.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("not true within " + limit.toMinutes() + " minutes: " + what);
            }
            Thread.sleep(5_000);
        }
    }
}
