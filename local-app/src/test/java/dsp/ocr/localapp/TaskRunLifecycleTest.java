package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeEc2;
import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Message;
import dsp.ocr.common.MessageCodec;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Storage;
import dsp.ocr.common.Terminate;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.core.exception.SdkClientException;

/**
 * Tasks 5.2 and 5.3 of scaling-and-lifecycle (0008): the client marks every manager at {@code terminate}, and while it
 * waits it checks once a minute that a manager is live and launches one if none is. All on the fakes. Each receive of the
 * response queue is a long poll of 20 seconds, so the test clock moves 20 seconds at every receive, and the safety net
 * checks at the third, the sixth and the ninth receive.
 */
class TaskRunLifecycleTest {
    private static final String BUCKET = FakeManager.BUCKET;
    private static final UUID TASK = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    @TempDir
    Path dir;

    private final FakeSqs sqs = new FakeSqs();
    private final FakeS3 s3 = new FakeS3();
    private final FakeEc2 ec2 = new FakeEc2();
    private final TestEc2.MutableClock clock = new TestEc2.MutableClock(TestEc2.NOW);
    private final Queues queues = new Queues(sqs, line -> { });
    private final FakeManager manager = new FakeManager(sqs, s3).install();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    private final MessageCodec codec = new MessageCodec();
    private final List<String> events = new CopyOnWriteArrayList<>();
    private final List<Duration> pauses = new CopyOnWriteArrayList<>();
    private final AtomicInteger receives = new AtomicInteger();
    private IntConsumer onRound = round -> { };
    private String firstManager;
    private Path jars;

    @BeforeEach
    void setUp() throws IOException {
        ec2.setClock(clock);
        jars = dir.resolve("dist");
        Files.createDirectories(jars);
        Files.writeString(jars.resolve("manager.jar"), "manager");
        Files.writeString(jars.resolve("worker.jar"), "worker");
        // Each receive of the response queue is one long poll: the clock moves 20 seconds, then the test may change the managers.
        sqs.beforeReceive(request -> {
            if (request.queueUrl().contains("response")) {
                int round = receives.incrementAndGet();
                clock.advance(Duration.ofSeconds(20));
                onRound.accept(round);
            }
        });
        firstManager = ec2.add("running", TestEc2.managerTags("active", TestEc2.NOW.minusSeconds(10), 0, 2));
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    private int run(boolean terminate, int cap) throws IOException {
        Path input = dir.resolve("input.txt");
        Files.writeString(input, "http://x/1.png\nhttp://x/2.png\nhttp://x/3.png\n");
        LocalAppArguments args = LocalAppArguments.parse(terminate
                ? new String[] {input.toString(), dir.resolve("out.html").toString(), "2", "5", "terminate"}
                : new String[] {input.toString(), dir.resolve("out.html").toString(), "2", "5"});
        ClientAws aws = new ClientAws(queues, new Storage(s3), QueueNames.SYSTEM, BUCKET, "us-east-1");
        ClientEc2 clientEc2 = TestEc2.over(ec2, s3, BUCKET, cap, jars, clock);
        RunLog log = new RunLog(events::add, events::add, events::add);
        return new TaskRun(args, aws, clientEc2, TASK, pauses::add, err, log).run();
    }

    /** The manager answers at the receive after this many empty ones, so that the safety net runs this many times at most. */
    private void doneAfter(int emptyRounds) {
        manager.emptyRoundsBeforeDone = emptyRounds;
    }

    /** What a live manager does: its heartbeat is the clock of the moment, as the manager writes it every 30 seconds. */
    private void keepAlive(String id, int clients) {
        ec2.createTags(r -> r.resources(id).tags(
                t -> t.key(Instances.HEARTBEAT).value(clock.instant().toString()),
                t -> t.key(Instances.CLIENTS).value(Integer.toString(clients))));
    }

    private List<Message> sent() {
        List<Message> messages = new ArrayList<>();
        sqs.sendRequests.forEach(r -> messages.add(codec.decode(r.messageBody())));
        return messages;
    }

    private boolean terminateWasSent() {
        return sent().stream().anyMatch(m -> m instanceof Terminate);
    }

    private boolean newTaskWasSent() {
        return sent().stream().anyMatch(m -> m instanceof NewTask);
    }

    private void fillWithWorkers(int count) {
        for (int i = 0; i < count; i++) {
            ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m-other"));
        }
    }

    // ---- 5.3 the safety net (0008)

    @Test
    void aLiveManagerThatIsFullIsEnoughAndNothingIsLaunched() throws IOException {
        doneAfter(7);
        onRound = round -> keepAlive(firstManager, 2);   // full, but alive
        assertEquals(0, run(false, 9));
        assertTrue(ec2.runRequests.isEmpty());
        assertEquals(3, ec2.describeRequests.size(), "the read at startup, and the checks at the third and the sixth receive");
        assertEquals("", err());
    }

    @Test
    void whenEveryManagerIsDeadItUploadsTheJarsLaunchesOneStartingManagerAndGoesOnWaiting() throws IOException {
        doneAfter(7);   // the manager's heartbeat was 10 seconds old at the start: 70 seconds at the third receive, 130 at the sixth
        assertEquals(0, run(false, 9));
        assertEquals(1, ec2.runRequests.size());
        assertTrue(s3.keys(BUCKET).contains("jars/manager.jar"));
        assertTrue(s3.keys(BUCKET).contains("jars/worker.jar"));
        Map<String, String> tags = new java.util.HashMap<>();
        ec2.runRequests.get(0).tagSpecifications().get(0).tags().forEach(t -> tags.put(t.key(), t.value()));
        assertEquals("manager", tags.get(Instances.ROLE));
        assertEquals("starting", tags.get(Instances.STATUS));
        assertEquals("1", tags.get(Instances.CLIENTS));
        assertEquals("2", tags.get(Instances.CAPACITY));
        assertTrue(events.stream().anyMatch(e -> e.contains("no live manager; the safety net launches one")), events.toString());
        assertTrue(events.stream().anyMatch(e -> e.contains("launched the manager")), events.toString());
        assertEquals("", err());
        assertTrue(Files.exists(dir.resolve("out.html")), "the client went on waiting and built its output");
    }

    @Test
    void aManagerThatIsShuttingDownIsNotLive() throws IOException {
        doneAfter(4);
        onRound = round -> {
            ec2.createTags(r -> r.resources(firstManager).tags(t -> t.key(Instances.STATUS).value("shutting-down")));
            keepAlive(firstManager, 0);
        };
        assertEquals(0, run(false, 9));
        assertEquals(1, ec2.runRequests.size());
    }

    @Test
    void aManagerThatIsMarkedForShutdownIsNotLive() throws IOException {
        doneAfter(4);
        onRound = round -> {
            ec2.createTags(r -> r.resources(firstManager).tags(t -> t.key(Instances.MARKED_FOR_SHUTDOWN).value("another client")));
            keepAlive(firstManager, 0);
        };
        assertEquals(0, run(false, 9));
        assertEquals(1, ec2.runRequests.size());
    }

    @Test
    void theManagersAreReadAtMostOnceAMinuteNotAtEveryReceive() throws IOException {
        doneAfter(5);   // receives 1 to 5: only the third is a check (the sixth is not reached)
        onRound = round -> keepAlive(firstManager, 0);
        assertEquals(0, run(false, 9));
        assertEquals(5, receives.get() - 1, "five empty receives");
        assertEquals(2, ec2.describeRequests.size(), "the read at startup and one check");
    }

    @Test
    void aSafetyNetThatFindsTheSystemFullLogsItLaunchesNothingAndKeepsWaiting() throws IOException {
        fillWithWorkers(8);   // the manager and 8 workers: 9 of 9
        doneAfter(7);
        assertEquals(0, run(false, 9));
        assertTrue(ec2.runRequests.isEmpty());
        assertTrue(events.stream().anyMatch(e -> e.contains("the system is full") && e.contains("9 of 9")), events.toString());
        assertEquals("", err());
        assertTrue(Files.exists(dir.resolve("out.html")));
    }

    @Test
    void aFailedLaunchOfTheSafetyNetIsLoggedAndTheNextCheckTriesAgain() throws IOException {
        ec2.failNext("runInstances", TestErrors.ec2WithCode("InsufficientInstanceCapacity"));
        doneAfter(10);   // dead at the sixth receive (the failed launch), the ninth is the next check
        assertEquals(0, run(false, 9));
        assertEquals(1, ec2.runRequests.size(), "the failed launch is not recorded, the next check's launch is");
        assertTrue(events.stream().anyMatch(e -> e.contains("could not launch a manager") && e.contains("InsufficientInstanceCapacity")),
                events.toString());
        assertEquals("", err());
    }

    @Test
    void aManagerThatTheSafetyNetLaunchedIsLiveWhileItStartsSoNoSecondOneIsLaunched() throws IOException {
        doneAfter(13);   // launched at the sixth receive; the ninth and the twelfth checks see it starting, with a fresh heartbeat
        assertEquals(0, run(false, 9));
        assertEquals(1, ec2.runRequests.size());
    }

    @Test
    void aFailedReadOfTheManagersInTheSafetyNetIsAFailedRoundOfTheWaitingLoop() throws IOException {
        ec2.failAfter("describeInstances", 1, TestErrors.ec2WithCode("RequestLimitExceeded"));
        doneAfter(4);
        assertEquals(0, run(false, 9));
        assertEquals(List.of(TaskRun.RETRY_PAUSE), pauses);
        assertTrue(events.stream().anyMatch(e -> e.contains("a round of the waiting loop failed")), events.toString());
        assertTrue(ec2.runRequests.isEmpty());
    }

    @Test
    void expiredCredentialsInTheSafetyNetStopTheClientAndTerminateIsNotSent() throws IOException {
        ec2.failAfter("describeInstances", 1, TestErrors.ec2WithCode("ExpiredToken"));
        doneAfter(5);
        assertEquals(1, run(true, 9));
        assertTrue(err().contains("the AWS credentials have expired (reading the tags of the managers)"), err());
        assertFalse(terminateWasSent());
        assertTrue(ec2.tagRequests.isEmpty(), "no manager is marked after expired credentials");
    }

    @Test
    void anAccessFailureInTheSafetyNetsLaunchStopsTheClient() throws IOException {
        ec2.failNext("runInstances", TestErrors.ec2WithCode("UnauthorizedOperation"));
        doneAfter(7);
        assertEquals(1, run(false, 9));
        assertTrue(err().contains("AWS refused the credentials or the permissions (launching the manager)"), err());
    }

    // ---- 5.2 the marking at terminate (0008)

    @Test
    void terminateMarksEveryManagerInOneCallWithTheClientId() throws IOException {
        String pending = ec2.add("pending", TestEc2.managerTags("starting", TestEc2.NOW, 1, 2));
        String shuttingDown = ec2.add("running", TestEc2.managerTags("shutting-down", TestEc2.NOW, 0, 2));
        assertEquals(0, run(true, 9));
        assertTrue(terminateWasSent());
        for (String id : List.of(firstManager, pending, shuttingDown)) {
            assertEquals(TASK.toString(), ec2.tagsOf(id).get(Instances.MARKED_FOR_SHUTDOWN), id);
        }
        assertEquals(1, ec2.tagRequests.size(), "one CreateTags for all of them");
        assertEquals(3, ec2.tagRequests.get(0).resources().size());
    }

    @Test
    void theMarkComesAfterTheTerminateMessage() throws IOException {
        sqs.afterSend(request -> {
            if (codec.decode(request.messageBody()) instanceof Terminate) {
                events.add("terminate sent; marks so far: " + ec2.tagRequests.size());
            }
        });
        assertEquals(0, run(true, 9));
        assertTrue(events.contains("terminate sent; marks so far: 0"), events.toString());
        assertEquals(1, ec2.tagRequests.size());
    }

    @Test
    void withoutTerminateNoManagerIsMarked() throws IOException {
        assertEquals(0, run(false, 9));
        assertTrue(ec2.tagRequests.isEmpty());
        assertFalse(ec2.tagsOf(firstManager).containsKey(Instances.MARKED_FOR_SHUTDOWN));
    }

    @Test
    void aFailedTerminateMessageStillMarksTheManagersAndTheStatusIs1() throws IOException {
        manager.afterDone = task -> sqs.failNext("sendMessage", SdkClientException.create("network down"));
        assertEquals(1, run(true, 9));
        assertTrue(err().contains("terminate was not sent"), err());
        assertEquals(TASK.toString(), ec2.tagsOf(firstManager).get(Instances.MARKED_FOR_SHUTDOWN));
        assertFalse(err().contains("not marked"), err());
    }

    @Test
    void expiredCredentialsOnTheTerminateMessageMarkNoManager() throws IOException {
        manager.afterDone = task -> sqs.failNext("sendMessage", TestErrors.sqsExpired());
        assertEquals(1, run(true, 9));
        assertTrue(ec2.tagRequests.isEmpty());
        assertFalse(ec2.tagsOf(firstManager).containsKey(Instances.MARKED_FOR_SHUTDOWN));
    }

    @Test
    void aFailedMarkingIsReportedWithItsReasonAndTheStatusIs1() throws IOException {
        ec2.failNext("createTags", TestErrors.ec2WithCode("RequestLimitExceeded"));
        assertEquals(1, run(true, 9));
        assertTrue(terminateWasSent(), "the message was sent");
        assertTrue(err().contains("The managers were not marked for shutdown"), err());
        assertTrue(err().contains("RequestLimitExceeded"), err());
    }

    @Test
    void aFailedReadOfTheManagersForTheMarkingIsReportedToo() throws IOException {
        ec2.failAfter("describeInstances", 1, TestErrors.ec2WithCode("RequestLimitExceeded"));
        assertEquals(1, run(true, 9));
        assertTrue(err().contains("The managers were not marked for shutdown"), err());
    }

    @Test
    void anAccessFailureOfTheMarkingIsReportedAsAnAccessFailureAndTheStatusIs1() throws IOException {
        ec2.failNext("createTags", TestErrors.ec2WithCode("UnauthorizedOperation"));
        assertEquals(1, run(true, 9));
        assertTrue(err().contains("AWS refused the credentials or the permissions (marking the managers for shutdown)"), err());
        assertTrue(err().contains("The managers were not marked for shutdown"), err());
    }

    @Test
    void withNoManagerAtAllThereIsNothingToMarkAndNoCall() throws IOException {
        ec2.setState(firstManager, "terminated");
        fillWithWorkers(9);                       // the system is full: no manager can be launched either
        assertEquals(1, run(true, 9));            // a full system is a failure of the run (0003, 0020)
        assertTrue(terminateWasSent());
        assertTrue(ec2.tagRequests.isEmpty(), "no manager exists, so no tagging call");
        assertFalse(err().contains("not marked for shutdown"), err());
        assertFalse(newTaskWasSent());
    }

    @Test
    void aMarkedManagerIsNotAvailableAtStartupSoANewOneIsLaunched() throws IOException {
        ec2.createTags(r -> r.resources(firstManager).tags(t -> t.key(Instances.MARKED_FOR_SHUTDOWN).value("another client")));
        keepAlive(firstManager, 0);
        assertEquals(0, run(false, 9));
        assertEquals(1, ec2.runRequests.size());
    }
}
