package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Ec2TestRun;
import dsp.ocr.common.Instances;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * E2 of scaling-and-lifecycle (task 6.2; 0003, 0008, 0024), against the real AWS, with AT MOST 2 INSTANCES: a full run of the
 * product's client ({@code dist/local-app.jar}, with {@code terminate}) on {@code samples/input-example.txt}, one manager and
 * the one worker that it launches (the global cap is 4, so the per-manager worker cap is 1).
 *
 * <p>What it records, without ending anything itself: (1) the order in the manager's log of the worker's termination against
 * the summary file and the done message; (2) whether the worker's log reached S3 although the manager ended the worker from
 * outside, and up to which time (the periodic upload of 0024); (3) EC2's reason for the end of each instance; (4) the output
 * against {@code out/local-integration.html}. The client's {@code terminate} comes after its done message, so the shutdown starts
 * after the task is finished: the order here is the done message first. The order of a task that completes during a shutdown is
 * tested locally ({@code ManagerLifecycleTest}).
 *
 * <p>Safety: the product's client launches the manager without the run's tag, so P2 is the safety: before the run the region
 * has no instance at all, so every instance with the system's role tag is this run's. A {@code finally} terminates (never
 * stops) whatever is left, a hard limit of 20 minutes, and the leftovers check of both regions at the end. Run on request:
 * {@code mvnw.cmd -Paws-tests verify -pl local-app -Dtest=ManagerEndsWorkerAwsTest}, after {@code mvnw.cmd install}.
 */
@Tag("aws")
class ManagerEndsWorkerAwsTest {
    private static final Duration HARD_LIMIT = Duration.ofMinutes(20);
    private static final Pattern LOG_TIME = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}) ");

    @TempDir
    Path dir;

    private final Instant start = Instant.now();

    @Test
    void theManagerTerminatesItsWorkerAndTheWorkersLogIsKept() throws Exception {
        Path settingsFile = Path.of(System.getProperty("settings.file"));
        Path repo = settingsFile.getParent().getParent();
        Settings fromFile = SettingsLoader.fromFile(settingsFile);
        Settings settings = new Settings(fromFile.awsRegion(), fromFile.s3Bucket(), fromFile.amiId(),
                fromFile.managerInstanceType(), fromFile.workerInstanceType(), 4);
        String runId = "e2-" + UUID.randomUUID().toString().substring(0, 8);

        try (Ec2TestRun run = Ec2TestRun.create(runId);
             SqsClient sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE);
             Ec2Client ec2 = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE)) {
            Instances instances = new Instances(ec2);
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
            assertTrue(keysUnder(s3, settings, "tasks/").isEmpty(), "objects under tasks/ before the run");

            Throwable failure = null;
            try {
                runIt(repo, settings, instances, storage, s3, ec2);
            } catch (Throwable t) {
                failure = t;
            } finally {
                try {
                    terminateEverythingOfTheRun(instances);
                } catch (Throwable t) {
                    failure = keep(failure, t);
                }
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

    private static Throwable keep(Throwable first, Throwable later) {
        if (first == null) {
            return later;
        }
        first.addSuppressed(later);
        return first;
    }

    private void runIt(Path repo, Settings settings, Instances instances, Storage storage, S3Client s3, Ec2Client ec2)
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

        // ---- while it runs: watch the worker's log in S3, to see the periodic upload of 0024 at work (read only)
        Map<String, String> workerLogSeen = new LinkedHashMap<>();
        String workerInstance = null;
        String managerInstance = null;
        String managerId = null;
        try {
            while (client.isAlive()) {
                checkLimit(client, instances, clientOut);
                for (Instances.Found i : instances.system()) {
                    if (Instances.ROLE_MANAGER.equals(i.tags().get(Instances.ROLE))) {
                        managerInstance = i.id();
                        // The manager writes its ID in its tags when it starts, after the instance is seen: read it again in every
                        // round until it is there (the first run of E2 failed because it was read once, too early).
                        if (managerId == null) {
                            managerId = i.tags().get(Instances.MANAGER_ID);
                        }
                    }
                    if (Instances.ROLE_WORKER.equals(i.tags().get(Instances.ROLE)) && workerInstance == null) {
                        workerInstance = i.id();
                        say("the worker " + i.id() + " was seen (" + i.state() + ")");
                    }
                }
                if (workerInstance != null) {
                    var info = headOf(s3, settings, "logs/worker-" + workerInstance + ".log");
                    if (info != null && !workerLogSeen.containsValue(info)) {
                        workerLogSeen.put(Instant.now().toString(), info);
                        say("the worker's log in S3 (read while the worker runs): " + info);
                    }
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
        assertTrue(managerInstance != null && workerInstance != null, "the manager and the worker were seen");
        if (managerId == null) {
            final String seen = managerInstance;
            managerId = instances.withTag(Instances.ROLE, List.of(Instances.ROLE_MANAGER), true).stream()
                    .filter(i -> i.id().equals(seen)).findFirst().map(i -> i.tags().get(Instances.MANAGER_ID)).orElse(null);
        }
        assertTrue(managerId != null, "the manager ID of the manager: it wrote it in its tags at startup");

        // ---- the output against the local run (the earlier EC2 run had 0 lines that differ)
        compareWithTheLocalRun(output, repo.resolve("out").resolve("local-integration.html"));

        // ---- who ends them: watched without ending anything ourselves
        List<Instances.Found> workers = instances.withTag(Instances.MANAGER_ID, List.of(managerId), true).stream()
                .filter(i -> Instances.ROLE_WORKER.equals(i.tags().get(Instances.ROLE))).toList();
        assertEquals(1, workers.size(), "exactly one worker, with the manager ID in its tag: " + workers);
        assertEquals(workerInstance, workers.get(0).id());
        waitForBothToEnd(instances, ec2, managerInstance, workerInstance);

        // ---- the logs (0024)
        String managerLog = readLog(storage, settings, "logs/manager-" + managerInstance + ".log");
        say("===== logs/manager-" + managerInstance + ".log =====\n" + managerLog + "===== end =====");
        assertTrue(storage.head(new S3Location(settings.s3Bucket(), "logs/worker-" + workerInstance + ".log")).isPresent(),
                "the worker's log reached S3 although the manager ended the worker from outside");
        String workerLog = readLog(storage, settings, "logs/worker-" + workerInstance + ".log");
        say("===== logs/worker-" + workerInstance + ".log =====\n" + workerLog + "===== end =====");

        // ---- (1) the order in the manager's log
        Instant workerTerminatedLine = timeOfLine(managerLog, "terminated its 1 worker(s)");
        Instant sentNowLine = timeOfLine(managerLog, "the summary files and the done messages are sent now");
        Instant taskFinished = timeOfLine(managerLog, " finished");
        Instant shutsDown = timeOfLine(managerLog, "the manager shuts down");
        say("ORDER IN THE MANAGER'S LOG (UTC): task finished (summary file written, done message sent) " + taskFinished
                + "; the shutdown starts " + shutsDown + " (" + triggerOf(managerLog) + "); the worker terminated "
                + workerTerminatedLine + "; the held finishes released " + sentNowLine);
        assertTrue(taskFinished != null && shutsDown != null && workerTerminatedLine != null, "the lines are in the manager's log");
        assertTrue(!shutsDown.isBefore(taskFinished), "the client's terminate came after the task was finished");
        assertTrue(!workerTerminatedLine.isBefore(shutsDown), "the worker is terminated in the shutdown");

        // ---- (2) how far the worker's log goes
        Instant lastLine = lastLogTime(workerLog);
        String stateTransition = ec2.describeInstances(r -> r.instanceIds(workers.get(0).id())).reservations().get(0)
                .instances().get(0).stateTransitionReason();
        say("THE WORKER'S LOG: the last line in S3 is at " + lastLine + " (the object: " + headOf(s3, settings,
                "logs/worker-" + workerInstance + ".log") + "); the manager's line 'terminated its worker' is at "
                + workerTerminatedLine + "; EC2's transition reason: " + stateTransition + "; the last line is "
                + secondsBetween(lastLine, workerTerminatedLine) + " s before the manager terminated the worker");
        Matcher task = Pattern.compile("task ([0-9a-f-]{36})").matcher(clientLog);
        assertTrue(task.find(), "the client's output names its task");
        assertTrue(workerLog.contains("image " + task.group(1) + " line "), "the worker's log in S3 has the image lines");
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

    // ---- logs and times

    private static String triggerOf(String managerLog) {
        for (String line : managerLog.split("\n")) {
            if (line.contains("the manager shuts down (")) {
                return line.substring(line.indexOf("shuts down (") + 12, line.indexOf("): it receives"));
            }
        }
        return "?";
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

    private static Instant lastLogTime(String log) {
        Instant last = null;
        for (String line : log.split("\n")) {
            Instant t = parse(line);
            if (t != null) {
                last = t;
            }
        }
        return last;
    }

    private static Instant parse(String line) {
        Matcher m = LOG_TIME.matcher(line);
        return m.find() ? LocalDateTime.parse(m.group(1).replace(' ', 'T')).toInstant(ZoneOffset.UTC) : null;
    }

    private static String secondsBetween(Instant from, Instant to) {
        return from == null || to == null ? "?" : Long.toString(Duration.between(from, to).toSeconds());
    }

    private static String headOf(S3Client s3, Settings settings, String key) {
        try {
            var head = s3.headObject(r -> r.bucket(settings.s3Bucket()).key(key));
            return "size " + head.contentLength() + ", last modified " + head.lastModified();
        } catch (software.amazon.awssdk.services.s3.model.NoSuchKeyException e) {
            return null;
        }
    }

    private static String readLog(Storage storage, Settings settings, String key) {
        return new String(storage.readBytes(new S3Location(settings.s3Bucket(), key))
                .orElseThrow(() -> new AssertionError("no log at " + key)), StandardCharsets.UTF_8);
    }

    // ---- waiting, limits, cleanup

    /**
     * Waits up to 8 minutes for the manager and the worker to reach {@code terminated} WITHOUT ending anything: the manager
     * ends the worker (TerminateInstances, reason {@code Client.UserInitiatedShutdown}), and user-data ends the manager
     * ({@code Client.InstanceInitiatedShutdown}, 0024).
     */
    private void waitForBothToEnd(Instances instances, Ec2Client ec2, String managerInstance, String workerInstance)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofMinutes(8).toNanos();
        Instant managerEnded = null;
        Instant workerEnded = null;
        while ((managerEnded == null || workerEnded == null) && System.nanoTime() < deadline) {
            if (managerEnded == null && "terminated".equals(stateOf(instances, managerInstance))) {
                managerEnded = Instant.now();
                say("the manager " + managerInstance + " is terminated, seen " + managerEnded);
            }
            if (workerEnded == null && "terminated".equals(stateOf(instances, workerInstance))) {
                workerEnded = Instant.now();
                say("the worker " + workerInstance + " is terminated, seen " + workerEnded);
            }
            Thread.sleep(2_000);
        }
        String managerReason = reasonOf(ec2, managerInstance);
        String workerReason = reasonOf(ec2, workerInstance);
        say("WHO ENDED THEM (EC2, before the finally of the test): manager: "
                + (managerEnded == null ? "NOT terminated in 8 minutes" : managerReason)
                + "; worker: " + (workerEnded == null ? "NOT terminated in 8 minutes" : workerReason));
        assertTrue(managerEnded != null, "the manager was not terminated by itself in 8 minutes");
        assertTrue(workerEnded != null, "the worker was not terminated in 8 minutes");
        assertTrue(managerReason.contains("InstanceInitiatedShutdown"), "the manager was not ended from inside: " + managerReason);
        assertTrue(workerReason.contains("UserInitiatedShutdown"), "the worker was not ended by a call from outside: " + workerReason);
    }

    private static String stateOf(Instances instances, String id) {
        return instances.withTag(Instances.ROLE, List.of(Instances.ROLE_MANAGER, Instances.ROLE_WORKER), true).stream()
                .filter(i -> i.id().equals(id)).findFirst().map(Instances.Found::state).orElse("unknown");
    }

    private static String reasonOf(Ec2Client ec2, String id) {
        var instance = ec2.describeInstances(r -> r.instanceIds(id)).reservations().get(0).instances().get(0);
        String code = instance.stateReason() == null ? "(no state reason)" : instance.stateReason().code();
        return "StateReason=" + code + ", StateTransitionReason=" + instance.stateTransitionReason();
    }

    private void checkLimit(Process client, Instances instances, Path clientOut) throws IOException {
        if (Duration.between(start, Instant.now()).compareTo(HARD_LIMIT) <= 0) {
            return;
        }
        client.destroyForcibly();
        String tail = Files.exists(clientOut) ? Files.readString(clientOut, StandardCharsets.UTF_8) : "(no output)";
        throw new AssertionError("STOPPED: the run took more than 20 minutes. Instances not terminated: " + instances.notTerminated()
                + "\nThe client's output so far:\n" + tail);
    }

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

    private static void say(String text) {
        System.out.println("E2: " + text);
    }
}
