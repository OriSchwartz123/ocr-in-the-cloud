package dsp.ocr.localapp;

import static dsp.ocr.localapp.ManagerEndsWorkerAwsTest.assertNothingNotTerminatedInBothRegions;
import static dsp.ocr.localapp.ManagerEndsWorkerAwsTest.checkQueuesAndTasks;
import static dsp.ocr.localapp.ManagerEndsWorkerAwsTest.compareWithTheLocalRun;
import static dsp.ocr.localapp.ManagerEndsWorkerAwsTest.headOf;
import static dsp.ocr.localapp.ManagerEndsWorkerAwsTest.keep;
import static dsp.ocr.localapp.ManagerEndsWorkerAwsTest.keysUnder;
import static dsp.ocr.localapp.ManagerEndsWorkerAwsTest.reasonOf;
import static dsp.ocr.localapp.ManagerEndsWorkerAwsTest.stateOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Ec2TestRun;
import dsp.ocr.common.Instances;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsLoader;
import dsp.ocr.common.Storage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * E3 of scaling-and-lifecycle (task 6.3; 0002, 0003, 0008, 0021), against the real AWS, with AT MOST 4 INSTANCES at any moment
 * (a global cap of 4): the crash of a manager. The product's client ({@code dist/local-app.jar}, WITHOUT {@code terminate}) runs
 * on {@code samples/input-example.txt}; manager 1 launches worker 1; once worker 1 is {@code running}, the test terminates
 * manager 1 from outside ({@code TerminateInstances}, no {@code terminate} message and no mark). What must happen: worker 1
 * notices that its manager is dead and ends, deleting manager 1's queues; the task message returns to the shared input queue;
 * the client's safety net launches manager 2, which receives the task, launches worker 2 and finishes it; the client gets its
 * done message and writes its output.
 *
 * <p>The test records a timeline (UTC) of the five events, and then ends manager 2 as a client's {@code terminate} would, with
 * the mark, so that the logs of manager 2 and worker 2 are complete. Safety: rule 1 (a guard at every poll: more than 4
 * instances that are not {@code terminated} stops the run), rule 2 and 3 (a {@code finally} terminates, never stops, whatever is
 * left; the leftovers check of both regions), and a hard limit of 20 minutes. Run on request:
 * {@code mvnw.cmd -Paws-tests verify -pl local-app -Dtest=ManagerCrashAwsTest}, after {@code mvnw.cmd install}.
 */
@Tag("aws")
class ManagerCrashAwsTest {
    private static final Duration HARD_LIMIT = Duration.ofMinutes(20);
    private static final Pattern CLIENT_TIME = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}) ");
    private static final Pattern LOG_TIME = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}) ");

    @TempDir
    Path dir;

    private final Instant start = Instant.now();
    private final List<String> timeline = new ArrayList<>();

    @Test
    void theManagerCrashesAndAnotherManagerFinishesTheTask() throws Exception {
        Path settingsFile = Path.of(System.getProperty("settings.file"));
        Path repo = settingsFile.getParent().getParent();
        Settings fromFile = SettingsLoader.fromFile(settingsFile);
        Settings settings = new Settings(fromFile.awsRegion(), fromFile.s3Bucket(), fromFile.amiId(),
                fromFile.managerInstanceType(), fromFile.workerInstanceType(), 4);
        String runId = "e3-" + UUID.randomUUID().toString().substring(0, 8);

        try (Ec2TestRun run = Ec2TestRun.create(runId);
             SqsClient sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE);
             Ec2Client ec2 = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE)) {
            Instances instances = new Instances(ec2);
            Storage storage = new Storage(s3);
            say("runId=" + runId + " ami=" + settings.amiId() + " managerType=" + settings.managerInstanceType()
                    + " workerType=" + settings.workerInstanceType() + " cap=" + settings.instancesGlobalCap());

            // ---- P2 and rule 1: the region is empty, and at most 4 instances are planned
            run.checkBeforeLaunch(4);
            if (!instances.system().isEmpty()) {
                throw new IllegalStateException("an instance of the system exists before the run. Nothing was launched.");
            }
            String inputQueue = null;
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
                inputQueue = url;
            }
            assertTrue(keysUnder(s3, settings, "tasks/").isEmpty(), "objects under tasks/ before the run");

            Throwable failure = null;
            try {
                runIt(repo, settings, instances, storage, s3, sqs, ec2, inputQueue);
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

    private void runIt(Path repo, Settings settings, Instances instances, Storage storage, S3Client s3, SqsClient sqs,
                       Ec2Client ec2, String inputQueueAtStart) throws Exception {
        // ---- the client: the product's JAR from dist/, with its own config copy (the cap 4), NO terminate
        Path work = Files.createDirectories(dir.resolve("client"));
        Path config = Files.createDirectories(work.resolve("config")).resolve("app.properties");
        List<String> lines = new ArrayList<>();
        for (String line : Files.readAllLines(repo.resolve("config").resolve("app.properties"))) {
            lines.add(line.startsWith("instances.global.cap=") ? "instances.global.cap=4" : line);
        }
        Files.write(config, lines);
        Path output = work.resolve("out.html");
        Path clientOut = work.resolve("client.log");
        Path javaBin = Path.of(System.getProperty("java.home"), "bin", "java");
        Process client = new ProcessBuilder(javaBin.toString(), "-jar", repo.resolve("dist").resolve("local-app.jar").toString(),
                repo.resolve("samples").resolve("input-example.txt").toString(), output.toString(), "2", "12")
                .directory(work.toFile()).redirectErrorStream(true).redirectOutput(clientOut.toFile()).start();
        say("the client started (no terminate)");

        String manager1 = null;
        String manager1Id = null;
        String worker1 = null;
        String manager2 = null;
        Instant killedAt = null;
        Instant inputVisibleAgain = null;
        java.util.Map<String, String> lastState = new java.util.HashMap<>();
        String inputQueue = inputQueueAtStart;
        try {
            while (client.isAlive()) {
                checkLimit(client, instances, clientOut);
                List<Instances.Found> system = instances.system();
                // Rule 1, at every poll: never more than 4 instances that are not terminated.
                int live = instances.notTerminated().size();
                if (live > 4) {
                    throw new AssertionError("RULE 1: " + live + " instances that are not terminated: " + instances.notTerminated());
                }
                for (Instances.Found i : system) {
                    String role = i.tags().get(Instances.ROLE);
                    if (!i.state().equals(lastState.put(i.id(), i.state()))) {
                        note(role + " " + i.id() + " is " + i.state());
                    }
                    if (Instances.ROLE_MANAGER.equals(role)) {
                        if (manager1 == null) {
                            manager1 = i.id();
                        } else if (!i.id().equals(manager1) && manager2 == null) {
                            manager2 = i.id();
                            note("MANAGER 2 SEEN: " + i.id() + " (launched " + i.launchTime() + ")");
                        }
                        if (i.id().equals(manager1) && manager1Id == null) {
                            manager1Id = i.tags().get(Instances.MANAGER_ID);
                        }
                    } else if (Instances.ROLE_WORKER.equals(role) && worker1 == null && manager2 == null) {
                        worker1 = i.id();
                    }
                }
                // ---- the crash: manager 1 is ended from outside once worker 1 is running (a call to EC2, nothing else)
                if (killedAt == null && manager1 != null && worker1 != null && "running".equals(lastState.get(worker1))) {
                    killedAt = Instant.now();
                    instances.terminate(List.of(manager1));
                    note("MANAGER 1 TERMINATED from outside: " + manager1 + " (worker 1 " + worker1 + " is running)");
                }
                // ---- the task returns to the shared input queue: the first poll that finds a visible message after the crash
                if (killedAt != null && inputVisibleAgain == null) {
                    if (inputQueue == null) {
                        inputQueue = sqs.listQueues(r -> r.queueNamePrefix("dsp-ocr-input")).queueUrls().stream().findFirst().orElse(null);
                    }
                    if (inputQueue != null) {
                        String url = inputQueue;
                        var a = sqs.getQueueAttributes(r -> r.queueUrl(url).attributeNamesWithStrings(
                                "ApproximateNumberOfMessages", "ApproximateNumberOfMessagesNotVisible")).attributesAsStrings();
                        if (!"0".equals(a.get("ApproximateNumberOfMessages"))) {
                            inputVisibleAgain = Instant.now();
                            note("THE TASK IS VISIBLE AGAIN in the shared input queue: " + a);
                        }
                    }
                }
                Thread.sleep(2_000);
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
        assertTrue(killedAt != null, "manager 1 was terminated by the test");
        assertTrue(manager2 != null, "a second manager was launched (by the client's safety net)");
        assertNotEquals(manager1, manager2);
        compareWithTheLocalRun(output, repo.resolve("out").resolve("local-integration.html"));

        // ---- end manager 2 as a client's terminate does (the mark), so that the logs of manager 2 and worker 2 are complete
        String m2 = manager2;
        String manager2Id = instances.withTag(Instances.ROLE, List.of(Instances.ROLE_MANAGER), true).stream()
                .filter(i -> i.id().equals(m2)).findFirst().orElseThrow().tags().get(Instances.MANAGER_ID);
        instances.tag(m2, java.util.Map.of(Instances.MARKED_FOR_SHUTDOWN, "e3-test"));
        note("MANAGER 2 MARKED for shutdown by the test, to end the run with complete logs");
        List<Instances.Found> workers2 = instances.withTag(Instances.MANAGER_ID, List.of(manager2Id), true).stream()
                .filter(i -> Instances.ROLE_WORKER.equals(i.tags().get(Instances.ROLE))).toList();
        List<Instances.Found> workers1 = instances.withTag(Instances.MANAGER_ID, List.of(manager1Id), true).stream()
                .filter(i -> Instances.ROLE_WORKER.equals(i.tags().get(Instances.ROLE))).toList();
        say("workers of manager 1: " + workers1.stream().map(Instances.Found::id).toList() + "; workers of manager 2: "
                + workers2.stream().map(Instances.Found::id).toList());
        assertEquals(1, workers1.size(), "one worker of manager 1");
        assertEquals(1, workers2.size(), "one worker of manager 2");
        waitUntilTerminated(instances, List.of(manager1, worker1, manager2, workers2.get(0).id()));

        // ---- the logs
        String m1Log = readLogOrNone(storage, settings, "logs/manager-" + manager1 + ".log");
        String w1Log = readLogOrNone(storage, settings, "logs/worker-" + worker1 + ".log");
        String m2Log = readLogOrNone(storage, settings, "logs/manager-" + manager2 + ".log");
        String w2Log = readLogOrNone(storage, settings, "logs/worker-" + workers2.get(0).id() + ".log");
        say("===== logs/manager-" + manager1 + ".log (manager 1, ended from outside) =====\n" + m1Log + "===== end =====");
        say("===== logs/worker-" + worker1 + ".log (worker 1) =====\n" + w1Log + "===== end =====");
        say("===== logs/manager-" + manager2 + ".log (manager 2) =====\n" + m2Log + "===== end =====");
        say("===== logs/worker-" + workers2.get(0).id() + ".log (worker 2) =====\n" + w2Log + "===== end =====");
        say("the logs in S3: manager 1 " + headOf(s3, settings, "logs/manager-" + manager1 + ".log") + "; worker 1 "
                + headOf(s3, settings, "logs/worker-" + worker1 + ".log"));

        // ---- the timeline (UTC)
        Matcher task = Pattern.compile("task ([0-9a-f-]{36})").matcher(clientLog);
        assertTrue(task.find(), "the client's output names its task");
        String taskId = task.group(1);
        say("THE TIMELINE (UTC; the client's lines are converted from its own zone):");
        say("  0. the client's new task sent: " + clientTime(clientLog, "new task sent"));
        say("  1. manager 1 terminated from outside (the test's call): " + killedAt + "; EC2: " + reasonOf(ec2, manager1));
        String stops = lineOf(w1Log, "the worker stops");
        say("  2. worker 1 declared its manager dead: " + stops);
        say("     worker 1 started: " + lineOf(w1Log, "worker started") + "\n     the manager that it watched had been ended at " + killedAt);
        say("  3. the client's safety net: " + clientTime(clientLog, "no live manager; the safety net launches one") + " -> "
                + clientTime(clientLog, "the safety net") + "; launched: " + lineOf(clientLog, "launched the manager i-")
                + "\n     manager 2 launched (EC2 LaunchTime): " + launchTimeOf(instances, manager2));
        say("  4. the task visible again in the shared input queue (the test's poll): " + inputVisibleAgain
                + "\n     manager 2 started the task: " + lineOf(m2Log, "task " + taskId + " started")
                + "\n     manager 2 started: " + lineOf(m2Log, "started at"));
        say("  5. the client received the done message: " + clientTime(clientLog, "done message received"));
        say("  manager 2's scaling lines: \n" + linesOf(m2Log, "scaling:"));
        say("  CAP: manager 2's lines that say the cap was reached: [" + linesOf(m2Log, "cap is reached") + "]");

        assertTrue(w1Log.contains("its manager is dead"), "worker 1 declared its manager dead: " + w1Log);
        assertTrue(m2Log.contains("task " + taskId + " started"), "manager 2 received the task again");
        assertTrue(clientLog.contains("done message received"), "the client got its done message");
    }

    // ---- reading logs and times

    private static String readLogOrNone(Storage storage, Settings settings, String key) {
        return storage.readBytes(new S3Location(settings.s3Bucket(), key)).map(b -> new String(b, StandardCharsets.UTF_8))
                .orElse("(NO LOG in S3 at " + key + ")\n");
    }

    private static String lineOf(String log, String contains) {
        for (String line : log.split("\n")) {
            if (line.contains(contains)) {
                return line.length() > 400 ? line.substring(0, 400) + "..." : line;
            }
        }
        return "(no such line: " + contains + ")";
    }

    private static String linesOf(String log, String contains) {
        StringBuilder out = new StringBuilder();
        for (String line : log.split("\n")) {
            if (line.contains(contains)) {
                out.append("    ").append(line.length() > 300 ? line.substring(0, 300) + "..." : line).append('\n');
            }
        }
        return out.toString();
    }

    /** The time of a line of the client's output, converted from the client's own zone to UTC, with the line's text. */
    private static String clientTime(String clientLog, String contains) {
        for (String line : clientLog.split("\n")) {
            if (line.contains(contains)) {
                Matcher m = CLIENT_TIME.matcher(line);
                if (m.find()) {
                    Instant t = LocalDateTime.parse(m.group(1).replace(' ', 'T')).atZone(ZoneId.systemDefault()).toInstant();
                    return t.toString();
                }
            }
        }
        return "(no such line: " + contains + ")";
    }

    private static Instant launchTimeOf(Instances instances, String id) {
        return instances.withTag(Instances.ROLE, List.of(Instances.ROLE_MANAGER, Instances.ROLE_WORKER), true).stream()
                .filter(i -> i.id().equals(id)).findFirst().map(Instances.Found::launchTime).orElse(null);
    }

    // ---- waiting, limits, cleanup

    private void note(String text) {
        String line = Instant.now() + "  " + text;
        timeline.add(line);
        say("[poll] " + line);
    }

    /** Waits up to 6 minutes for the instances to reach terminated WITHOUT ending anything more; the finally comes after. */
    private void waitUntilTerminated(Instances instances, List<String> ids) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofMinutes(6).toNanos();
        while (System.nanoTime() < deadline) {
            if (ids.stream().allMatch(id -> "terminated".equals(stateOf(instances, id)))) {
                say("all of " + ids + " are terminated, seen " + Instant.now());
                return;
            }
            Thread.sleep(3_000);
        }
        say("NOT all terminated in 6 minutes: " + ids.stream().map(id -> id + "=" + stateOf(instances, id)).toList());
    }

    private void checkLimit(Process client, Instances instances, Path clientOut) throws Exception {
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

    private static void say(String text) {
        System.out.println("E3: " + text);
    }
}
