package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Done;
import dsp.ocr.common.Ec2TestRun;
import dsp.ocr.common.Instances;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsLoader;
import dsp.ocr.common.Storage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Task 7.3 of ec2-deployment, against the real AWS: a full run on EC2 with AT MOST 2 INSTANCES, a manager and the one worker
 * that it launches. The client is the product's own JAR from {@code dist/}, run as a process on {@code samples/input-example.txt}
 * with {@code terminate}; its working folder holds a copy of {@code config/app.properties} with the global cap 4, so the
 * manager's per-manager worker cap is 1 (design D9). While it runs, the test sends a second task whose input file does not exist
 * (P4, design D12): the manager must end it with {@code input file not found}.
 *
 * <p>The product's client launches the manager without the run's tag, so the safety of this test is P2: before the run the
 * region has no instance at all, and so every instance with the system's role tag is this run's. In a {@code finally}
 * the test terminates (never stops) every instance with that tag, and a worker found by its manager ID, and waits until they are
 * {@code terminated}. A hard limit of 20 minutes: after it the test stops, shows where it is stuck, and the {@code finally}
 * terminates everything. It records whether the manager and the worker reached {@code terminated} by themselves (the exit
 * of the process and the end of user-data, 0024) before the {@code finally} acted.
 *
 * <p>Run on request: {@code mvnw.cmd -Paws-tests verify -pl local-app -Dtest=FullRunOnEc2AwsTest}, after {@code mvnw.cmd install}.
 */
@Tag("aws")
class FullRunOnEc2AwsTest {
    private static final Duration HARD_LIMIT = Duration.ofMinutes(20);
    private static final Pattern LOG_TIME = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}) ");

    @TempDir
    Path dir;

    private final Instant start = Instant.now();

    @Test
    void aFullRunOnEc2WithOneManagerAndOneWorker() throws Exception {
        Path settingsFile = Path.of(System.getProperty("settings.file"));
        Path repo = settingsFile.getParent().getParent();
        Settings fromFile = SettingsLoader.fromFile(settingsFile);
        Settings settings = new Settings(fromFile.awsRegion(), fromFile.s3Bucket(), fromFile.amiId(),
                fromFile.managerInstanceType(), fromFile.workerInstanceType(), 4);
        String runId = "f1-" + UUID.randomUUID().toString().substring(0, 8);

        try (Ec2TestRun run = Ec2TestRun.create(runId);
             SqsClient sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE);
             Ec2Client ec2 = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE)) {
            Instances instances = new Instances(ec2);
            Queues queues = new Queues(sqs);
            Storage storage = new Storage(s3);
            say("runId=" + runId + " ami=" + settings.amiId() + " managerType=" + settings.managerInstanceType()
                    + " workerType=" + settings.workerInstanceType() + " cap=" + settings.instancesGlobalCap());

            // ---- P2 and rule 1: the region is empty, and at most 2 instances are planned
            run.checkBeforeLaunch(2);
            if (!instances.system().isEmpty()) {
                throw new IllegalStateException("an instance of the system exists before the run. Nothing was launched.");
            }
            for (String url : sqs.listQueues(r -> r.queueNamePrefix("dsp-ocr-")).queueUrls()) {
                var attributes = sqs.getQueueAttributes(r -> r.queueUrl(url).attributeNamesWithStrings(
                        "ApproximateNumberOfMessages", "ApproximateNumberOfMessagesNotVisible")).attributesAsStrings();
                if (!"0".equals(attributes.get("ApproximateNumberOfMessages"))
                        || !"0".equals(attributes.get("ApproximateNumberOfMessagesNotVisible"))) {
                    throw new IllegalStateException("a queue is not empty before the run: " + url + " " + attributes);
                }
                if (!url.endsWith("dsp-ocr-input")) {
                    throw new IllegalStateException("a queue of an earlier run exists before the run: " + url);
                }
            }
            List<String> tasksBefore = keysUnder(s3, settings, "tasks/");
            assertTrue(tasksBefore.isEmpty(), "objects under tasks/ before the run: " + tasksBefore);

            // The run, then the finally that terminates what is left, then the checks of the end: the checks run also after a
            // failure, and a failure of the run is never hidden by one of them (it is the one that is thrown).
            Throwable failure = null;
            try {
                runIt(repo, settings, instances, queues, storage, ec2);
            } catch (Throwable t) {
                failure = t;
            } finally {
                try {
                    terminateEverythingOfTheRun(instances);
                } catch (Throwable t) {
                    failure = keep(failure, t);
                }
                // ---- the end: nothing that is not terminated, in both regions; nothing left in the queues or under tasks/
                try {
                    assertNothingNotTerminatedInBothRegions(settings);
                } catch (Throwable t) {
                    failure = keep(failure, t);
                }
                try {
                    checkQueuesAndTasks(sqs, s3, settings);
                } catch (Throwable t) {
                    failure = keep(failure, t);
                }
            }
            if (failure instanceof Exception e) {
                throw e;
            }
            if (failure instanceof Error e) {
                throw e;
            }
        }
    }

    /** The first failure stays the one that is thrown; a later one is added to it as suppressed. */
    private static Throwable keep(Throwable first, Throwable later) {
        if (first == null) {
            return later;
        }
        first.addSuppressed(later);
        return first;
    }

    private void runIt(Path repo, Settings settings, Instances instances, Queues queues, Storage storage, Ec2Client ec2)
            throws Exception {
        // ---- the client: the product's JAR from dist/, with its own config copy (the cap 4), terminate at the end
        Path work = Files.createDirectories(dir.resolve("client"));
        Path config = Files.createDirectories(work.resolve("config")).resolve("app.properties");
        List<String> lines = new ArrayList<>();
        for (String line : Files.readAllLines(repo.resolve("config").resolve("app.properties"))) {
            lines.add(line.startsWith("instances.global.cap=") ? "instances.global.cap=4" : line);
        }
        Files.write(config, lines);
        Path output = work.resolve("out.html");
        Path clientOut = work.resolve("client.log");
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Process client = new ProcessBuilder(java.toString(), "-jar", repo.resolve("dist").resolve("local-app.jar").toString(),
                repo.resolve("samples").resolve("input-example.txt").toString(), output.toString(), "2", "12", "terminate")
                .directory(work.toFile()).redirectErrorStream(true).redirectOutput(clientOut.toFile()).start();
        say("the client started (the product's local-app.jar from dist/)");

        UUID badTask = UUID.randomUUID();
        String badResponseQueue = null;
        Done badDone = null;
        Instant managerActiveSeen = null;
        Instances.Found manager = null;
        try {
            // ---- while the client runs: wait for the manager to be active, then send the task with a missing input file (P4)
            while (client.isAlive() || badDone == null) {
                checkLimit(client, instances, queues, clientOut);
                if (managerActiveSeen == null) {
                    List<Instances.Found> managers = instances.managers();
                    manager = managers.isEmpty() ? null : managers.get(0);
                    if (manager != null && "active".equals(manager.tags().get(Instances.STATUS))) {
                        managerActiveSeen = Instant.now();
                        say("the manager " + manager.id() + " is active (launched " + manager.launchTime() + ", seen active "
                                + managerActiveSeen + ")");
                        badResponseQueue = queues.createResponseQueue(QueueNames.SYSTEM, badTask);
                        String inputQueue = queues.createInputQueue(QueueNames.SYSTEM);
                        S3Location missing = new S3Location(settings.s3Bucket(), "tasks/" + badTask + "/input.txt");
                        queues.send(inputQueue, new NewTask(badTask, missing, badResponseQueue, 12, 2));
                        say("sent the second task " + badTask + " whose input file does not exist");
                    }
                } else if (badResponseQueue != null && badDone == null) {
                    Optional<dsp.ocr.common.Received> received = queues.receive(badResponseQueue, Done.class);
                    if (received.isPresent()) {
                        badDone = (Done) received.get().message();
                        queues.delete(badResponseQueue, received.get().receiptHandle());
                        say("the second task's done message: errorDescription=" + badDone.errorDescription()
                                + " summaryFile=" + badDone.summaryFile());
                    }
                }
                if (!client.isAlive() && badResponseQueue == null) {
                    break; // the client ended and the manager never became active: nothing more to wait for here
                }
                Thread.sleep(3_000);
            }
        } finally {
            if (client.isAlive()) {
                client.destroyForcibly();
            }
        }
        client.waitFor();
        String clientLog = Files.readString(clientOut, StandardCharsets.UTF_8);
        say("===== the client's output (exit " + client.exitValue() + ") =====\n" + clientLog + "===== end of the client's output =====");
        assertEquals(0, client.exitValue(), "the client exits with status 0");

        // ---- the second task: input file not found (P4)
        assertTrue(badDone != null, "the second task got no done message");
        assertTrue(badDone.errorDescription() != null && badDone.errorDescription().startsWith("input file not found"),
                "P4: the second task must end with 'input file not found', not " + badDone);
        if (badResponseQueue != null) {
            queues.deleteQueue(badResponseQueue);
        }

        // ---- the JARs were uploaded by the client
        assertTrue(storage.head(new S3Location(settings.s3Bucket(), "jars/manager.jar")).isPresent(), "jars/manager.jar");
        assertTrue(storage.head(new S3Location(settings.s3Bucket(), "jars/worker.jar")).isPresent(), "jars/worker.jar");

        // ---- the output against the local run of local-integration
        compareWithTheLocalRun(output, repo.resolve("out").resolve("local-integration.html"));

        // ---- the manager and the worker: who ended them? Watched without terminating anything.
        // The manager is the one that was SEEN in this run. EC2 still lists the terminated instances of earlier runs for about an
        // hour, so "the first manager" of a listing that includes them is the wrong one.
        assertTrue(manager != null && managerActiveSeen != null, "the manager of this run was never seen active");
        String managerInstance = manager.id();
        String managerId = manager.tags().get(Instances.MANAGER_ID);
        assertTrue(managerId != null && !managerId.isEmpty(), "the manager's tags have its manager ID: " + manager.tags());
        List<Instances.Found> workers = instances.withTag(Instances.MANAGER_ID, List.of(managerId), true).stream()
                .filter(i -> Instances.ROLE_WORKER.equals(i.tags().get(Instances.ROLE))).toList();
        assertEquals(1, workers.size(), "exactly one worker, with the manager ID in its tag (P1): " + workers);
        String workerInstance = workers.get(0).id();
        say("manager " + managerInstance + " (manager ID " + managerId + "), worker " + workerInstance + " launched "
                + workers.get(0).launchTime());
        waitForBothToEndByThemselves(instances, ec2, managerInstance, workerInstance);

        // ---- the logs that user-data kept (0024)
        String managerLog = readLog(storage, settings, "logs/manager-" + managerInstance + ".log");
        String workerLog = readLog(storage, settings, "logs/worker-" + workerInstance + ".log");
        say("===== logs/manager-" + managerInstance + ".log =====\n" + managerLog + "===== end =====");
        say("===== logs/worker-" + workerInstance + ".log =====\n" + workerLog + "===== end =====");

        // ---- the worker's log: one line per image, with the task ID
        Matcher task = Pattern.compile("task ([0-9a-f-]{36})").matcher(clientLog);
        assertTrue(task.find(), "the client's output names its task");
        String taskId = task.group(1);
        Matcher image = Pattern.compile("image " + taskId + " line (\\d+): (success|permanent error|transient error), download (\\d+) ms, (ocr (\\d+) ms|no ocr)")
                .matcher(workerLog);
        TreeSet<Integer> distinctLines = new TreeSet<>();
        int imageLines = 0;
        while (image.find()) {
            imageLines++;
            distinctLines.add(Integer.parseInt(image.group(1)));
        }
        say("the worker's log has " + imageLines + " image lines, for " + distinctLines.size() + " distinct lines of the input file");
        assertEquals(24, distinctLines.size(), "one info line at least for each of the 24 links");

        // ---- the times
        printTimes(managerLog, workerLog, clientLog, workers.get(0).launchTime(), manager.launchTime());
    }

    // ---- the comparison with the local run

    private static void compareWithTheLocalRun(Path ec2Output, Path local) throws IOException {
        List<String> a = paragraphs(Files.readString(local, StandardCharsets.UTF_8));
        List<String> b = paragraphs(Files.readString(ec2Output, StandardCharsets.UTF_8));
        say("the output: " + b.size() + " lines (the local run of local-integration: " + a.size() + ")");
        assertEquals(a.size(), b.size(), "the same number of lines as the local run");
        int different = 0;
        for (int i = 0; i < a.size(); i++) {
            if (!link(a.get(i)).equals(link(b.get(i)))) {
                throw new AssertionError("line " + (i + 1) + " is another link: " + link(a.get(i)) + " / " + link(b.get(i)));
            }
            if (!a.get(i).equals(b.get(i))) {
                different++;
                say("line " + (i + 1) + " DIFFERS\n  local: " + shorten(a.get(i)) + "\n  ec2:   " + shorten(b.get(i)));
            }
        }
        say("lines that differ from the local run: " + different + " of " + a.size());
    }

    private static List<String> paragraphs(String html) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("<p>(.*?)</p>", Pattern.DOTALL).matcher(html);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static String link(String paragraph) {
        Matcher m = Pattern.compile("^<img src=\"([^\"]*)\">").matcher(paragraph);
        return m.find() ? m.group(1) : paragraph.split(" ", 2)[0];
    }

    private static String shorten(String s) {
        return s.length() > 220 ? s.substring(0, 220) + "..." : s;
    }

    // ---- the times

    private static void printTimes(String managerLog, String workerLog, String clientLog, Instant workerLaunch, Instant managerLaunch) {
        Instant managerProcess = firstLogTime(managerLog);
        Instant managerStarted = timeOfLine(managerLog, "started at");
        Instant workerProcess = firstLogTime(workerLog);
        Instant firstImage = timeOfLine(workerLog, "image ");
        Instant lastImage = lastTimeOfLine(workerLog, "image ");
        Instant newTaskSent = timeOfLine(clientLog, "new task sent");
        Instant done = timeOfLine(clientLog, "done message received");
        say("TIMES (UTC):\n"
                + "  manager: instance launched " + managerLaunch + ", process started " + managerProcess + " (+" + secondsBetween(managerLaunch, managerProcess) + " s), "
                + "tags written / queues created " + managerStarted + " (+" + secondsBetween(managerLaunch, managerStarted) + " s)\n"
                + "  worker:  instance launched " + workerLaunch + ", process started " + workerProcess + " (+" + secondsBetween(workerLaunch, workerProcess) + " s), "
                + "first image line " + firstImage + "\n"
                + "  processing: first image line " + firstImage + " -> last image line " + lastImage + " = " + secondsBetween(firstImage, lastImage) + " s\n"
                + "  client: new task sent " + newTaskSent + " -> done message received " + done + " = " + secondsBetween(newTaskSent, done) + " s\n"
                + "  worker launched " + secondsBetween(managerStarted, workerLaunch) + " s after the manager's startup line");
    }

    private static Instant timeOfLine(String log, String contains) {
        for (String line : log.split("\n")) {
            if (line.contains(contains)) {
                Instant t = parse(line);
                if (t != null) {
                    return t;
                }
            }
        }
        return null;
    }

    private static Instant lastTimeOfLine(String log, String contains) {
        Instant last = null;
        for (String line : log.split("\n")) {
            if (line.contains(contains)) {
                Instant t = parse(line);
                if (t != null) {
                    last = t;
                }
            }
        }
        return last;
    }

    private static Instant firstLogTime(String log) {
        for (String line : log.split("\n")) {
            Instant t = parse(line);
            if (t != null) {
                return t;
            }
        }
        return null;
    }

    /** The time of a log line: its first 23 characters, in the zone of the machine that wrote it (UTC on EC2; the client's own is local). */
    private static Instant parse(String line) {
        Matcher m = LOG_TIME.matcher(line);
        return m.find() ? LocalDateTime.parse(m.group(1).replace(' ', 'T')).toInstant(ZoneOffset.UTC) : null;
    }

    private static String secondsBetween(Instant from, Instant to) {
        return from == null || to == null ? "?" : Long.toString(Duration.between(from, to).toSeconds());
    }

    // ---- waiting, limits, cleanup

    /**
     * Waits up to 8 minutes for the manager and the worker to reach {@code terminated} WITHOUT terminating anything: the test
     * makes no call that ends an instance before this ends (the {@code finally} comes after). Reports, for each, when it was
     * seen terminated and what EC2 says ended it: {@code Client.InstanceInitiatedShutdown} is the {@code shutdown -h now} of
     * user-data (0024); {@code User initiated} would be a call to {@code TerminateInstances}. One that is not terminated in
     * 8 minutes, or whose reason is not the shutdown from inside, fails the test (user-data did not end it).
     */
    private void waitForBothToEndByThemselves(Instances instances, Ec2Client ec2, String managerInstance, String workerInstance)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofMinutes(8).toNanos();
        Instant managerEnded = null;
        Instant workerEnded = null;
        long begun = System.nanoTime();
        while ((managerEnded == null || workerEnded == null) && System.nanoTime() < deadline) {
            if (managerEnded == null && "terminated".equals(stateOf(instances, managerInstance))) {
                managerEnded = Instant.now();
                say("the manager " + managerInstance + " is terminated, seen " + managerEnded + " ("
                        + (System.nanoTime() - begun) / 1_000_000_000 + " s after the client ended)");
            }
            if (workerEnded == null && "terminated".equals(stateOf(instances, workerInstance))) {
                workerEnded = Instant.now();
                say("the worker " + workerInstance + " is terminated, seen " + workerEnded + " ("
                        + (System.nanoTime() - begun) / 1_000_000_000 + " s after the client ended)");
            }
            Thread.sleep(2_000);
        }
        String managerReason = reasonOf(ec2, managerInstance);
        String workerReason = reasonOf(ec2, workerInstance);
        say("WHO ENDED THEM (EC2's reason, before the finally of the test): manager: "
                + (managerEnded == null ? "NOT terminated in 8 minutes" : managerReason)
                + "; worker: " + (workerEnded == null ? "NOT terminated in 8 minutes" : workerReason));
        assertTrue(managerEnded != null, "the manager was not terminated by itself in 8 minutes: user-data did not end it");
        assertTrue(workerEnded != null, "the worker was not terminated by itself in 8 minutes: user-data did not end it");
        assertTrue(managerReason.contains("InstanceInitiatedShutdown"), "the manager was not ended from inside: " + managerReason);
        assertTrue(workerReason.contains("InstanceInitiatedShutdown"), "the worker was not ended from inside: " + workerReason);
    }

    private static String stateOf(Instances instances, String id) {
        return instances.withTag(Instances.ROLE, List.of(Instances.ROLE_MANAGER, Instances.ROLE_WORKER), true).stream()
                .filter(i -> i.id().equals(id)).findFirst().map(Instances.Found::state).orElse("unknown");
    }

    /** What EC2 records as the reason of the last transition of the instance. */
    private static String reasonOf(Ec2Client ec2, String id) {
        var instance = ec2.describeInstances(r -> r.instanceIds(id)).reservations().get(0).instances().get(0);
        String code = instance.stateReason() == null ? "(no state reason)" : instance.stateReason().code();
        return "StateReason=" + code + ", StateTransitionReason=" + instance.stateTransitionReason();
    }

    /** The hard limit of 20 minutes: show where the run is stuck, and fail; the finally terminates everything. */
    private void checkLimit(Process client, Instances instances, Queues queues, Path clientOut) throws IOException {
        if (Duration.between(start, Instant.now()).compareTo(HARD_LIMIT) <= 0) {
            return;
        }
        client.destroyForcibly();
        String tail = Files.exists(clientOut) ? Files.readString(clientOut, StandardCharsets.UTF_8) : "(no output)";
        throw new AssertionError("STOPPED: the run took more than 20 minutes. Instances not terminated: " + instances.notTerminated()
                + "\nThe client's output so far:\n" + tail);
    }

    /** Terminates, never stops, every instance with the system's role tag and the workers by manager ID; waits for terminated. */
    private void terminateEverythingOfTheRun(Instances instances) throws InterruptedException {
        for (int round = 0; round < 40; round++) {
            List<Instances.Found> left = new ArrayList<>(instances.system());
            if (left.isEmpty()) {
                return;
            }
            say("the finally terminates: " + left.stream().map(i -> i.id() + "(" + i.state() + ")").toList());
            instances.terminate(left.stream().filter(i -> !i.state().equals("shutting-down")).map(Instances.Found::id).toList());
            Thread.sleep(10_000);
        }
        throw new AssertionError("not terminated after 400 seconds; terminate by hand: " + instances.system());
    }

    private static void assertNothingNotTerminatedInBothRegions(Settings settings) {
        for (String region : List.of("us-east-1", "us-west-2")) {
            Settings inRegion = new Settings(region, settings.s3Bucket(), settings.amiId(), settings.managerInstanceType(),
                    settings.workerInstanceType(), settings.instancesGlobalCap());
            try (Ec2Client client = AwsClients.ec2(inRegion, CredentialsSource.CREDENTIALS_FILE)) {
                List<Instances.Found> found = new Instances(client).notTerminated();
                say("leftovers " + region + ": " + found.size() + " instance(s) not terminated");
                assertTrue(found.isEmpty(), region + ": " + found);
            }
        }
    }

    private static void checkQueuesAndTasks(SqsClient sqs, S3Client s3, Settings settings) {
        List<String> left = new ArrayList<>();
        for (String prefix : List.of("dsp-ocr-worker-", "dsp-ocr-results-", "dsp-ocr-response-")) {
            left.addAll(sqs.listQueues(r -> r.queueNamePrefix(prefix)).queueUrls());
        }
        keysUnder(s3, settings, "tasks/").forEach(k -> left.add("s3://<bucket>/" + k));
        say("leftovers in the queues and under tasks/: " + left);
        assertTrue(left.isEmpty(), "left after the run: " + left);
    }

    private static List<String> keysUnder(S3Client s3, Settings settings, String prefix) {
        return s3.listObjectsV2(ListObjectsV2Request.builder().bucket(settings.s3Bucket()).prefix(prefix).build())
                .contents().stream().map(o -> o.key()).toList();
    }

    private static String readLog(Storage storage, Settings settings, String key) {
        return new String(storage.readBytes(new S3Location(settings.s3Bucket(), key))
                .orElseThrow(() -> new AssertionError("no log at " + key)), StandardCharsets.UTF_8);
    }

    private static void say(String text) {
        System.out.println("FullRunOnEc2AwsTest: " + text);
    }
}
