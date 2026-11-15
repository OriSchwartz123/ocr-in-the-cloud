package dsp.ocr.localapp;

import static dsp.ocr.localapp.ManagerOnEc2AwsTest.checkAfter;
import static dsp.ocr.localapp.ManagerOnEc2AwsTest.checkBefore;
import static dsp.ocr.localapp.ManagerOnEc2AwsTest.onlyInstanceOfTheRun;
import static dsp.ocr.localapp.ManagerOnEc2AwsTest.read;
import static dsp.ocr.localapp.ManagerOnEc2AwsTest.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * E1 of scaling-and-lifecycle (task 6.1; 0008): {@code terminate} by tag, with no task, on the real AWS. ONE manager instance,
 * launched by the client's own step ({@code TaskRun.ensureManager}) with the run's tag and a global cap of 4, and then marked
 * for shutdown by the client's own marking ({@code TaskRun.markManagers}), with no {@code terminate} message at all: the tag
 * alone has to reach the manager. It reads the tag in its heartbeat round, writes {@code shutting-down}, deletes its two
 * queues and exits, and user-data uploads its log and shuts the instance down.
 *
 * <p>Safety (rules 1-4 of the proposal): one instance in the region at any moment, refused if the region has any other that is
 * not {@code terminated}; the instance is terminated, never stopped, in {@link Ec2TestRun#close()}, also when the test fails,
 * and that ends with the leftovers check in both regions. Run it only on request, after {@code mvnw.cmd install}:
 * {@code mvnw.cmd -Paws-tests verify -pl local-app -Dtest=TerminateByTagAwsTest}.
 */
@Tag("aws")
class TerminateByTagAwsTest {
    private static final Duration WAIT_FOR_START = Duration.ofMinutes(8);
    private static final Duration WAIT_FOR_SHUTDOWN = Duration.ofMinutes(5);

    @TempDir
    Path dir;

    @Test
    void aMarkAloneShutsTheManagerDownAndItsInstanceEndsTerminated() throws Exception {
        Path settingsFile = Path.of(System.getProperty("settings.file"));
        Settings fromFile = SettingsLoader.fromFile(settingsFile);
        // The cap of 4 is the smallest that Settings allows (design D9 of ec2-deployment).
        Settings settings = new Settings(fromFile.awsRegion(), fromFile.s3Bucket(), fromFile.amiId(),
                fromFile.managerInstanceType(), fromFile.workerInstanceType(), 4);
        Path dist = settingsFile.getParent().getParent().resolve("dist");
        String runId = "e1-" + UUID.randomUUID().toString().substring(0, 8);
        UUID clientId = UUID.randomUUID();

        try (Ec2TestRun run = Ec2TestRun.create(runId);
             SqsClient sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE);
             Ec2Client ec2 = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE)) {
            System.out.println("E1: runId=" + runId + " clientId=" + clientId + " ami=" + settings.amiId() + " managerType="
                    + settings.managerInstanceType() + " cap=" + settings.instancesGlobalCap());
            Instances instances = new Instances(ec2);
            Queues queues = new Queues(sqs);
            Storage storage = new Storage(s3);

            // ---- P2 and rule 1, before anything is launched
            checkBefore(sqs, instances, run);

            // ---- the client's own step launches the manager (one instance)
            ClientAws aws = new ClientAws(queues, storage, QueueNames.SYSTEM, settings.s3Bucket(), settings.awsRegion());
            ClientEc2 clientEc2 = new ClientEc2(instances, new Launcher(ec2, instances, settings, run.tags()),
                    new JarUpload(storage, settings.s3Bucket(), dist), settings, Clock.systemUTC());
            LocalAppArguments args = LocalAppArguments.parse(new String[] {
                    Files.writeString(dir.resolve("unused.txt"), "http://x/1.png\n").toString(), "out.html", "2", "5", "terminate"});
            ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
            TaskRun client = new TaskRun(args, aws, clientEc2, clientId, Sleeper.THREAD,
                    new PrintStream(errBytes, true, StandardCharsets.UTF_8), RunLog.SLF4J);
            client.ensureManager();
            String id = onlyInstanceOfTheRun(instances, runId).id();
            System.out.println("E1: launched " + id);

            waitUntil(WAIT_FOR_START, "the manager's status becomes active",
                    () -> "active".equals(read(instances, runId, id).tags().get(Instances.STATUS)));
            System.out.println("E1: the manager is active: " + read(instances, runId, id).tags());

            // ---- the client's marking, and nothing else: no terminate message is sent
            Instant marked = Instant.now();
            assertTrue(client.markManagers(), "the managers were marked: " + errBytes.toString(StandardCharsets.UTF_8));
            assertEquals(clientId.toString(), read(instances, runId, id).tags().get(Instances.MARKED_FOR_SHUTDOWN));
            System.out.println("E1: marked at " + marked);

            waitUntil(WAIT_FOR_SHUTDOWN, "the manager writes shutting-down",
                    () -> "shutting-down".equals(read(instances, runId, id).tags().get(Instances.STATUS)));
            Instant shuttingDown = Instant.now();
            System.out.println("E1: shutting-down seen " + Duration.between(marked, shuttingDown).toSeconds() + " s after the mark; tags="
                    + read(instances, runId, id).tags());
            assertEquals(clientId.toString(), read(instances, runId, id).tags().get(Instances.MARKED_FOR_SHUTDOWN),
                    "the manager never overwrites the client's mark");

            waitUntil(WAIT_FOR_SHUTDOWN, "the instance becomes terminated",
                    () -> "terminated".equals(read(instances, runId, id).state()));
            System.out.println("E1: terminated " + Duration.between(marked, Instant.now()).toSeconds() + " s after the mark; state="
                    + read(instances, runId, id).state());

            // ---- the log that user-data kept (0024)
            String key = "logs/manager-" + id + ".log";
            String log = new String(storage.readBytes(new S3Location(settings.s3Bucket(), key)).orElseThrow(
                    () -> new AssertionError("no log at " + key)), StandardCharsets.UTF_8);
            System.out.println("E1: ===== " + key + " =====\n" + log + "===== end of the log =====");
            assertTrue(log.contains("marked for shutdown by client " + clientId), "the log names the mark and the client");
            assertTrue(log.contains("the manager shuts down"), "the log has the shutdown");
            assertTrue(log.contains("the manager has shut down"), "the log has the end of the shutdown");

            // ---- P2 after the run: the manager's two queues are gone, and nothing else of the run is left
            checkAfter(sqs, s3, settings);
        }
    }
}
