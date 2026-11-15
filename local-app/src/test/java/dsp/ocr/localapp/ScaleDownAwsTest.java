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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * E4 of scaling-and-lifecycle (task 6.4; 0003, 0008, 0024), against the real AWS, with AT MOST 3 INSTANCES at any moment: a
 * manager and its two workers (a global cap of 5 gives a per-manager worker cap of 2; {@code worker-files-n} 1 makes the target 2
 * for the 24 links). The client's own code runs in this process on {@code samples/input-example.txt}, WITHOUT {@code terminate}
 * and with the manager launched with the run's tag.
 *
 * <p>What must happen after the task is finished: with an empty worker queue the target is 0, so the manager's two workers are 2
 * above it, over the margin of 1; after 3 rounds in a row of 30 seconds it terminates one worker (the one launched last) and keeps
 * one; the kept worker runs on; and after 5 minutes with no active task the manager shuts down by itself, terminates the kept
 * worker, and ends. The worker that scale-down terminated has run for minutes, so its log in S3 is the evidence of the periodic
 * upload (0024): the test reads it and compares its last line with the time of the termination.
 *
 * <p>Safety: rule 1 (a guard at every poll: more than 4 instances that are not {@code terminated} stops the run), rules 2 and 3
 * (a {@code finally} terminates, never stops, whatever is left; the leftovers check of both regions), and a hard limit of 25
 * minutes. Run on request: {@code mvnw.cmd -Paws-tests verify -pl local-app -Dtest=ScaleDownAwsTest}, after
 * {@code mvnw.cmd install}.
 */
@Tag("aws")
class ScaleDownAwsTest {
    private static final Duration HARD_LIMIT = Duration.ofMinutes(25);
    private static final Pattern LOG_TIME = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3}) ");

    @TempDir
    Path dir;

    private final Instant start = Instant.now();

    @Test
    void oneWorkerIsShutDownAndThenTheManagerShutsDownWithNoClients() throws Exception {
        Path settingsFile = Path.of(System.getProperty("settings.file"));
        Path repo = settingsFile.getParent().getParent();
        Settings fromFile = SettingsLoader.fromFile(settingsFile);
        Settings settings = new Settings(fromFile.awsRegion(), fromFile.s3Bucket(), fromFile.amiId(),
                fromFile.managerInstanceType(), fromFile.workerInstanceType(), 5);
        String runId = "e4-" + UUID.randomUUID().toString().substring(0, 8);

        try (Ec2TestRun run = Ec2TestRun.create(runId);
             SqsClient sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE);
             Ec2Client ec2 = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE)) {
            Instances instances = new Instances(ec2);
            Queues queues = new Queues(sqs);
            Storage storage = new Storage(s3);
            say("runId=" + runId + " ami=" + settings.amiId() + " managerType=" + settings.managerInstanceType()
                    + " workerType=" + settings.workerInstanceType() + " cap=" + settings.instancesGlobalCap()
                    + " (per-manager worker cap " + settings.perManagerWorkerCap() + ")");

            // ---- P2 and rule 1: the region is empty, at most 3 instances are planned (4 is the limit of a test)
            run.checkBeforeLaunch(3);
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
                runIt(repo, settings, run, instances, queues, storage, s3, ec2);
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

    private void runIt(Path repo, Settings settings, Ec2TestRun run, Instances instances, Queues queues, Storage storage,
                       S3Client s3, Ec2Client ec2) throws Exception {
        // ---- the client's own code, in this process, in a thread: the manager is launched with the run's tag (rule 2)
        ClientAws aws = new ClientAws(queues, storage, QueueNames.SYSTEM, settings.s3Bucket(), settings.awsRegion());
        ClientEc2 clientEc2 = new ClientEc2(instances, new Launcher(ec2Client(settings), instances, settings, run.tags()),
                new JarUpload(storage, settings.s3Bucket(), repo.resolve("dist")), settings, Clock.systemUTC());
        Path output = dir.resolve("out.html");
        LocalAppArguments args = LocalAppArguments.parse(new String[] {
                repo.resolve("samples").resolve("input-example.txt").toString(), output.toString(), "2", "1"});
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        AtomicInteger status = new AtomicInteger(-1);
        Instant[] doneAt = new Instant[1];
        Thread client = new Thread(() -> {
            status.set(new TaskRun(args, aws, clientEc2, UUID.randomUUID(), Sleeper.THREAD,
                    new PrintStream(errBytes, true, StandardCharsets.UTF_8), RunLog.SLF4J).run());
            doneAt[0] = Instant.now();
        }, "client");
        client.start();
        say("the client started (in this process, no terminate, worker-files-n 1)");

        // ---- poll: the states of the manager and of its workers, every 2 seconds, with the guard of rule 1
        Map<String, String> lastState = new HashMap<>();
        String manager = null;
        String managerIdTag = null;
        Instant managerTerminatedSeen = null;
        Instant firstWorkerEndedSeen = null;
        String firstWorkerEnded = null;
        int peak = 0;
        Instant endBy = null;
        while (true) {
            if (Duration.between(start, Instant.now()).compareTo(HARD_LIMIT) > 0) {
                throw new AssertionError("STOPPED: the run took more than 25 minutes. Not terminated: " + instances.notTerminated());
            }
            int live = instances.notTerminated().size();
            peak = Math.max(peak, live);
            if (live > 4) {
                throw new AssertionError("RULE 1: " + live + " instances that are not terminated: " + instances.notTerminated());
            }
            List<Instances.Found> all = instances.withTag(Instances.ROLE, List.of(Instances.ROLE_MANAGER, Instances.ROLE_WORKER), true);
            for (Instances.Found i : all) {
                String role = i.tags().get(Instances.ROLE);
                if (Instances.ROLE_MANAGER.equals(role) && runTagged(i, run)) {
                    manager = i.id();
                    managerIdTag = i.tags().get(Instances.MANAGER_ID);
                }
                boolean ofTheRun = i.id().equals(manager) || (Instances.ROLE_WORKER.equals(role) && managerIdTag != null
                        && managerIdTag.equals(i.tags().get(Instances.MANAGER_ID)));
                if (ofTheRun && !i.state().equals(lastState.put(i.id(), i.state()))) {
                    note(role + " " + i.id() + " is " + i.state());
                }
            }
            if (manager != null) {
                String m = manager;
                List<Instances.Found> workers = workersOf(instances, m);
                if (firstWorkerEnded == null && client.isAlive() == false) {
                    for (Instances.Found w : workers) {
                        if ("shutting-down".equals(w.state()) || "terminated".equals(w.state())) {
                            firstWorkerEnded = w.id();
                            firstWorkerEndedSeen = Instant.now();
                            note("THE FIRST WORKER IS ENDED: " + w.id() + " (" + w.state() + "), the manager is " + stateOf(instances, m));
                        }
                    }
                }
                if (managerTerminatedSeen == null && "terminated".equals(stateOf(instances, m))) {
                    managerTerminatedSeen = Instant.now();
                    note("THE MANAGER IS TERMINATED: " + m);
                }
                boolean everyoneEnded = managerTerminatedSeen != null
                        && workers.stream().allMatch(w -> "terminated".equals(w.state()));
                if (!client.isAlive() && everyoneEnded) {
                    break;
                }
            }
            if (!client.isAlive() && endBy == null) {
                endBy = Instant.now().plus(Duration.ofMinutes(12));
                note("THE CLIENT ENDED (status " + status.get() + "); the manager must now scale down and shut down");
            }
            if (endBy != null && Instant.now().isAfter(endBy)) {
                throw new AssertionError("12 minutes after the client ended the manager and its workers are not all terminated");
            }
            Thread.sleep(2_000);
        }
        client.join();
        say("peak of instances that were not terminated at a poll: " + peak);
        assertEquals(0, status.get(), "the client exits with status 0: " + errBytes.toString(StandardCharsets.UTF_8));
        compareWithTheLocalRun(output, repo.resolve("out").resolve("local-integration.html"));

        // ---- who, and the logs (read only, after everything has ended)
        final String managerInstance = manager;
        List<Instances.Found> workers = workersOf(instances, managerInstance);
        assertEquals(2, workers.size(), "two workers of the manager: " + workers);
        workers.sort(Comparator.comparing(Instances.Found::launchTime));
        Instances.Found first = workers.get(0);
        Instances.Found last = workers.get(1);
        say("workers by launch time: " + first.id() + " (launched " + first.launchTime() + "), " + last.id() + " (launched "
                + last.launchTime() + ")");
        say("WHO ENDED THEM (EC2): manager " + manager + ": " + reasonOf(ec2, manager) + "; worker " + first.id() + ": "
                + reasonOf(ec2, first.id()) + "; worker " + last.id() + ": " + reasonOf(ec2, last.id()));

        String managerLog = readOrNone(storage, settings, "logs/manager-" + manager + ".log");
        String firstLog = readOrNone(storage, settings, "logs/worker-" + first.id() + ".log");
        String lastLog = readOrNone(storage, settings, "logs/worker-" + last.id() + ".log");
        say("===== logs/manager-" + manager + ".log =====\n" + managerLog + "===== end =====");
        say("===== logs/worker-" + first.id() + ".log (the first launched) =====\n" + trimImageLines(firstLog) + "===== end =====");
        say("===== logs/worker-" + last.id() + ".log (the last launched) =====\n" + trimImageLines(lastLog) + "===== end =====");

        // ---- (1) when the first worker was ended, and after how many rounds
        Instant taskFinished = timeOfLine(managerLog, " finished");
        Instant scaledDown = timeOfLine(managerLog, "shutting down the worker");
        say("(1) the task finished at " + taskFinished + "; the scale-down line: " + lineOf(managerLog, "shutting down the worker")
                + "\n    that is " + secondsBetween(taskFinished, scaledDown) + " s after the task finished (3 rounds of 30 s, and the "
                + "round in which the target fell)");
        assertTrue(scaledDown != null, "the manager shut one worker down by scale-down");
        assertTrue(managerLog.contains("shutting down the worker " + last.id()), "the worker launched last was the one shut down");

        // ---- (2) the manager's own shutdown for no clients, and the other worker
        Instant shutsDown = timeOfLine(managerLog, "the manager shuts down");
        Instant workersTerminated = timeOfLine(managerLog, "the manager terminated its");
        say("(2) " + lineOf(managerLog, "the manager shuts down") + "\n    " + lineOf(managerLog, "the manager terminated its")
                + "\n    the shutdown began " + secondsBetween(taskFinished, shutsDown) + " s after the task finished (the limit is 300 s, "
                + "checked every 30 s)");
        assertTrue(managerLog.contains("no clients for"), "the trigger is no clients: " + lineOf(managerLog, "the manager shuts down"));
        assertTrue(managerLog.contains("terminated its 1 worker(s): [" + first.id() + "]"),
                "the manager terminated the worker that was kept: " + lineOf(managerLog, "the manager terminated its"));

        // ---- (3) the log of the worker that scale-down ended
        Instant lastLine = lastLogTime(lastLog);
        String lastModified = headOf(s3, settings, "logs/worker-" + last.id() + ".log");
        say("(3) the log of the worker that scale-down ended, " + last.id() + ": " + (lastModified == null ? "NOT IN S3" : "in S3, " + lastModified)
                + "\n    its last line is at " + lastLine + "; the manager's scale-down line is at " + scaledDown + "; EC2's reason: "
                + reasonOf(ec2, last.id()) + "\n    the last line is " + secondsBetween(lastLine, scaledDown) + " s before the scale-down line");
        assertTrue(lastModified != null, "the log of the worker that was ended from outside is in S3");
        // The periodic upload (0024) is seen in the time the OBJECT was last written, not in its last line: an idle worker writes
        // no line (the first run of E4 compared the last line, and failed on that, not on the product).
        Instant objectWritten = lastModifiedOf(s3, settings, "logs/worker-" + last.id() + ".log");
        say("    the object was last written " + secondsBetween(objectWritten, scaledDown) + " s before the scale-down line");
        assertTrue(objectWritten != null && scaledDown != null
                        && !objectWritten.isAfter(scaledDown.plusSeconds(2)) && !objectWritten.isBefore(scaledDown.minusSeconds(35)),
                "the log in S3 was written at most about 30 seconds before the termination: " + objectWritten + " / " + scaledDown);
    }

    // ---- helpers

    private static Ec2Client ec2Client(Settings settings) {
        return AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE);
    }

    private static Instant lastModifiedOf(S3Client s3, Settings settings, String key) {
        try {
            return s3.headObject(r -> r.bucket(settings.s3Bucket()).key(key)).lastModified();
        } catch (software.amazon.awssdk.services.s3.model.NoSuchKeyException e) {
            return null;
        }
    }

    private static boolean runTagged(Instances.Found i, Ec2TestRun run) {
        return run.runId().equals(i.tags().get(Instances.TEST_RUN));
    }

    private static List<Instances.Found> workersOf(Instances instances, String managerInstance) {
        String managerId = instances.withTag(Instances.ROLE, List.of(Instances.ROLE_MANAGER), true).stream()
                .filter(i -> i.id().equals(managerInstance)).findFirst().map(i -> i.tags().get(Instances.MANAGER_ID)).orElse(null);
        if (managerId == null) {
            return new ArrayList<>();
        }
        return new ArrayList<>(instances.withTag(Instances.MANAGER_ID, List.of(managerId), true).stream()
                .filter(i -> Instances.ROLE_WORKER.equals(i.tags().get(Instances.ROLE))).toList());
    }

    private static String readOrNone(Storage storage, Settings settings, String key) {
        return storage.readBytes(new S3Location(settings.s3Bucket(), key)).map(b -> new String(b, StandardCharsets.UTF_8))
                .orElse("(NO LOG in S3 at " + key + ")\n");
    }

    /** The worker's log without the line per image and the OCR leak warnings: they are many and say nothing here. */
    private static String trimImageLines(String log) {
        StringBuilder out = new StringBuilder();
        int skipped = 0;
        for (String line : log.split("\n")) {
            if (line.contains("ended with PermanentError") || line.contains("ended with TransientError") || line.contains("LEAK!")) {
                skipped++;
            } else {
                out.append(line).append('\n');
            }
        }
        return out + "(" + skipped + " image and warning lines left out)\n";
    }

    private static String lineOf(String log, String contains) {
        for (String line : log.split("\n")) {
            if (line.contains(contains)) {
                return line.length() > 360 ? line.substring(0, 360) + "..." : line;
            }
        }
        return "(no such line: " + contains + ")";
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

    private void note(String text) {
        say("[poll] " + Instant.now() + "  " + text);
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
        System.out.println("E4: " + text);
    }
}
