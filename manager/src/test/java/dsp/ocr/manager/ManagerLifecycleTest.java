package dsp.ocr.manager;

import static dsp.ocr.manager.ManagerTestEnvironment.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.Done;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Terminate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;

/**
 * Tasks 4.2, 4.3 and 4.4 of scaling-and-lifecycle (0002, 0008): the manager's shutdown, with its three triggers (the tag
 * that the client writes, a {@code terminate} message, and no clients) and its one procedure, on {@code FakeSqs},
 * {@code FakeS3} and {@code FakeEc2}. The manager runs in a thread, as on an instance; its heartbeat round runs every 10
 * milliseconds, and its clock is the test's {@code clockNow}.
 */
class ManagerLifecycleTest {
    private static final String CLIENT = "11111111-1111-1111-1111-111111111111";

    private final ManagerTestEnvironment env = new ManagerTestEnvironment();
    private ManagerTestEnvironment.Running running;
    private String instance;
    private final String managerId = ManagerTestEnvironment.MANAGER_ID.toString();

    @AfterEach
    void endTheManager() {
        if (running != null && !running.ended()) {
            try {
                env.sqs.deleteQueue(r -> r.queueUrl(env.resultsQueue));
            } catch (RuntimeException ignored) {
                // already gone
            }
            running.await();
        }
    }

    /** The instance as the client left it: launched as {@code starting}, with one client (0002). */
    private void launchedByTheClient(Map<String, String> extraTags) {
        Map<String, String> tags = new java.util.HashMap<>(Map.of(Instances.ROLE, Instances.ROLE_MANAGER,
                Instances.STATUS, "starting", Instances.CLIENTS, "1", Instances.CAPACITY, "2",
                Instances.HEARTBEAT, "2026-11-14T09:59:00Z"));
        tags.putAll(extraTags);
        // The launch time of the instance is the one the fake's clock gives (0022): the tests of a terminate depend on it.
        env.ec2.setClock(Clock.fixed(ManagerTestEnvironment.LAUNCH, ZoneOffset.UTC));
        instance = env.ec2.add("running", tags);
        env.instanceId = instance;
    }

    private void startOnEc2(int managerClientsN) {
        env.heartbeatInterval = Duration.ofMillis(10);
        launchedByTheClient(Map.of());
        env.prepareQueues();
        running = env.new Running(true, managerClientsN);
        waitUntil(() -> "active".equals(tag(Instances.STATUS)) || "shutting-down".equals(tag(Instances.STATUS)));
    }

    private String tag(String key) {
        return env.ec2.tagsOf(instance).get(key);
    }

    private void markForShutdown() {
        env.ec2.createTags(r -> r.resources(instance).tags(t -> t.key(Instances.MARKED_FOR_SHUTDOWN).value(CLIENT)));
    }

    private void waitUntilShuttingDown() {
        waitUntil(() -> "shutting-down".equals(tag(Instances.STATUS)));
    }

    private String worker(String state, String forManager) {
        return env.ec2.add(state, Map.of(Instances.ROLE, Instances.ROLE_WORKER, Instances.MANAGER_ID, forManager));
    }

    private record Started(UUID id, String responseQueue, List<ImageTask> imageTasks) {
    }

    private Started startTask(String content, int expectedImageTasksInTheQueue) {
        UUID id = env.uploadInput(content);
        String response = env.sendNewTask(id);
        waitUntil(() -> env.sqs.messageCount(env.workerQueue) >= expectedImageTasksInTheQueue);
        return new Started(id, response, List.of());
    }

    private void sendResult(ImageTask task) {
        env.queues.send(env.resultsQueue, ManagerTestEnvironment.resultFor(task));
    }

    private static Set<String> terminatedIds(dsp.ocr.common.FakeEc2 ec2) {
        Set<String> ids = new java.util.HashSet<>();
        ec2.terminateRequests.forEach(r -> ids.addAll(r.instanceIds()));
        return ids;
    }

    // ---- 4.4: the mark, read in the heartbeat round (0008)

    @Test
    void aMarkWhileTheManagerServesATaskStartsTheShutdownLogsTheClientAndWritesShuttingDown() {
        startOnEc2(2);
        Started task = startTask("http://x/a.png\n", 1);
        List<ImageTask> imageTasks = env.takeImageTasks();

        markForShutdown();
        waitUntilShuttingDown();

        assertTrue(env.log.infos.stream().anyMatch(l -> l.contains(CLIENT) && l.contains("marked for shutdown")), env.log.infos.toString());
        assertFalse(running.ended(), "the manager waits for the task it has");
        sendResult(imageTasks.get(0));
        assertEquals(task.id(), env.awaitDone(task.responseQueue()).taskId());
        assertEquals(0, running.await());
        assertFalse(env.sqs.queueExists(env.workerQueue));
        assertFalse(env.sqs.queueExists(env.resultsQueue));
        assertTrue(env.sqs.queueExists(env.inputQueue), "a manager never deletes the shared input queue");
    }

    @Test
    void aMarkThatWasWrittenWhileTheManagerBootedStartsTheShutdownAtTheFirstHeartbeatRound() {
        env.heartbeatInterval = Duration.ofMillis(10);
        launchedByTheClient(Map.of(Instances.MARKED_FOR_SHUTDOWN, CLIENT));
        env.prepareQueues();

        running = env.new Running(true, 2);

        assertEquals(0, running.await());
        assertEquals("shutting-down", tag(Instances.STATUS));
        assertEquals(CLIENT, tag(Instances.MARKED_FOR_SHUTDOWN), "the client's mark is never overwritten");
        assertFalse(env.sqs.queueExists(env.workerQueue));
    }

    @Test
    void theManagerNeverWritesTheMarkedForShutdownKey() {
        startOnEc2(2);
        markForShutdown();
        assertEquals(0, running.await());

        long writesOfTheKey = env.ec2.tagRequests.stream()
                .filter(r -> r.tags().stream().anyMatch(t -> t.key().equals(Instances.MARKED_FOR_SHUTDOWN))).count();
        assertEquals(1, writesOfTheKey, "only the test's own write");
        assertEquals("shutting-down", tag(Instances.STATUS));
    }

    @Test
    void aFailedReadOfTheOwnTagsIsLoggedAndTheNextRoundReadsAgain() {
        startOnEc2(2);
        int reads = env.ec2.describeRequests.size();
        env.ec2.failNext("describeInstances", Ec2Exception.builder().message("server error").build());

        waitUntil(() -> env.log.errors.stream().anyMatch(l -> l.contains("heartbeat") && l.contains("failed")));
        waitUntil(() -> env.ec2.describeRequests.size() >= reads + 3);

        assertFalse(running.ended());
        markForShutdown();
        assertEquals(0, running.await());
    }

    // ---- 4.2: one shutdown for three triggers; a task received after it started

    @Test
    void aNewTaskThatAReceiveReturnsAfterTheShutdownStartedIsReleasedAndNotProcessed() {
        startOnEc2(2);
        java.util.concurrent.atomic.AtomicInteger imageTasksSent = new java.util.concurrent.atomic.AtomicInteger();
        env.sqs.afterSend(request -> {
            if (request.queueUrl().equals(env.workerQueue)) {
                imageTasksSent.incrementAndGet();
            }
        });
        // A task that is still running keeps the shutdown waiting, as in reality, while a long poll that began earlier returns.
        Started first = startTask("http://x/a.png\n", 1);
        List<ImageTask> imageTasks = env.takeImageTasks();
        AtomicBoolean armed = new AtomicBoolean(true);
        env.sqs.beforeReceive(request -> {
            if (request.queueUrl().equals(env.inputQueue) && armed.compareAndSet(true, false)) {
                markForShutdown();
                waitUntilShuttingDown();
                env.sendNewTask(env.uploadInput("http://x/late.png\n")); // the long poll returns it now
            }
        });
        waitUntil(() -> !armed.get());
        waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("was received after the shutdown started")));

        assertFalse(running.ended(), "the manager waits for the task it has");
        sendResult(imageTasks.get(0));
        env.awaitDone(first.responseQueue());
        assertEquals(0, running.await());

        assertEquals(1, imageTasksSent.get(), "only the image task of the first task: none for the late one");
        assertEquals(1, env.sqs.messageCount(env.inputQueue), "the late task is still in the shared input queue");
        synchronized (env.sqs) {
            assertTrue(env.sqs.visibilityRequests.stream().anyMatch(r -> r.queueUrl().equals(env.inputQueue)
                    && r.visibilityTimeout() == 0), "its message was released at once");
        }
    }

    @Test
    void aTerminateMessageThatArrivesWhileTheShutdownIsRunningIsDeletedAndTheShutdownGoesOnOnce() {
        startOnEc2(2);
        Started task = startTask("http://x/a.png\n", 1);
        List<ImageTask> imageTasks = env.takeImageTasks();
        AtomicBoolean armed = new AtomicBoolean(true);
        env.sqs.beforeReceive(request -> {
            if (request.queueUrl().equals(env.inputQueue) && armed.compareAndSet(true, false)) {
                markForShutdown();
                waitUntilShuttingDown();
                env.sqs.setClock(Clock.fixed(ManagerTestEnvironment.LAUNCH.plusSeconds(10), ZoneOffset.UTC));
                env.queues.send(env.inputQueue, new Terminate(UUID.randomUUID()));
            }
        });
        waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("the shutdown is already running because of")));

        sendResult(imageTasks.get(0));
        env.awaitDone(task.responseQueue());
        assertEquals(0, running.await());

        assertEquals(0, env.sqs.messageCount(env.inputQueue), "the terminate message is deleted");
        assertEquals(1, env.log.infos.stream().filter(l -> l.contains("the manager shuts down")).count(), env.log.infos.toString());
        assertFalse(env.sqs.queueExists(env.workerQueue));
    }
    @Test
    void aTerminateMessageStartsTheShutdownOnEc2AsWellAndWritesShuttingDown() {
        startOnEc2(2);
        assertEquals(0, running.terminate());
        assertEquals("shutting-down", tag(Instances.STATUS));
    }

    @Test
    void aLocalManagerWritesNoTagTerminatesNoInstanceAndIgnoresTheMarkAndNoClients() {
        env.prepareQueues();
        env.noClientsTime = Duration.ofMillis(1);
        worker("running", managerId);
        running = env.new Running(2);
        ManagerTestEnvironment.pause(200);
        assertFalse(running.ended(), "a local manager never shuts down with no clients");

        assertEquals(0, running.terminate());

        assertTrue(env.ec2.describeRequests.isEmpty() && env.ec2.tagRequests.isEmpty() && env.ec2.terminateRequests.isEmpty(),
                "a local manager makes no call to EC2");
    }

    // ---- 4.3: the order of the assignment

    @Test
    void aTaskThatCompletesFirstWaitsForTheOtherAndNoDoneMessageIsSentBeforeTheWorkersAreTerminated() {
        startOnEc2(2);
        String w1 = worker("running", managerId);
        String w2 = worker("stopped", managerId);
        String ofAnotherManager = worker("running", UUID.randomUUID().toString());
        String terminatedAlready = worker("terminated", managerId);
        List<Integer> terminationsWhenADoneWasSent = new CopyOnWriteArrayList<>();
        env.sqs.afterSend(request -> {
            if (request.queueUrl().contains("response")) {
                terminationsWhenADoneWasSent.add(env.ec2.terminateRequests.size());
            }
        });
        Started a = startTask("http://x/a.png\n", 1);
        Started b = startTask("http://x/b.png\n", 2);
        List<ImageTask> imageTasks = env.takeImageTasks();
        ImageTask ofA = imageTasks.stream().filter(t -> t.taskId().equals(a.id())).findFirst().orElseThrow();
        ImageTask ofB = imageTasks.stream().filter(t -> t.taskId().equals(b.id())).findFirst().orElseThrow();
        markForShutdown();
        waitUntilShuttingDown();

        sendResult(ofA);
        ManagerTestEnvironment.pause(200);
        assertEquals(0, env.sqs.messageCount(a.responseQueue()), "A is complete, but its done message waits for B");
        assertFalse(env.s3.keys(ManagerTestEnvironment.BUCKET).contains("tasks/" + a.id() + "/summary.jsonl"), "and so does its summary file");
        assertTrue(env.ec2.terminateRequests.isEmpty(), "the workers run while a result is still to come");
        assertFalse(running.ended());

        sendResult(ofB);
        Done doneA = env.awaitDone(a.responseQueue());
        Done doneB = env.awaitDone(b.responseQueue());

        assertEquals(a.id(), doneA.taskId());
        assertEquals(b.id(), doneB.taskId());
        assertEquals(Set.of(w1, w2), terminatedIds(env.ec2), "all of its workers, the stopped one too, and nothing else");
        assertFalse(terminatedIds(env.ec2).contains(ofAnotherManager));
        assertFalse(terminatedIds(env.ec2).contains(terminatedAlready));
        assertEquals(1, env.ec2.terminateRequests.size());
        assertTrue(env.ec2.stopRequests.isEmpty(), "the system terminates and never stops");
        assertEquals(2, terminationsWhenADoneWasSent.size());
        assertTrue(terminationsWhenADoneWasSent.stream().allMatch(n -> n == 1), "both done messages came after the termination");
        assertTrue(env.s3.keys(ManagerTestEnvironment.BUCKET).contains("tasks/" + a.id() + "/summary.jsonl"));
        assertTrue(env.s3.keys(ManagerTestEnvironment.BUCKET).contains("tasks/" + b.id() + "/summary.jsonl"));
        assertEquals(0, running.await());
    }

    @Test
    void aShutdownWithNoTaskTerminatesTheWorkersAndWritesNoSummaryAndSendsNoDone() {
        startOnEc2(2);
        String w = worker("running", managerId);

        markForShutdown();
        assertEquals(0, running.await());

        assertEquals(Set.of(w), terminatedIds(env.ec2));
        assertTrue(env.s3.keys(ManagerTestEnvironment.BUCKET).stream().noneMatch(k -> k.endsWith("summary.jsonl")));
        assertFalse(env.sqs.queueExists(env.workerQueue));
        assertFalse(env.sqs.queueExists(env.resultsQueue));
    }

    @Test
    void aFailedTerminationOfTheWorkersIsLoggedAndTheShutdownGoesOn() {
        startOnEc2(2);
        worker("running", managerId);
        env.ec2.failNext("terminateInstances", Ec2Exception.builder().message("server error").build());

        markForShutdown();

        assertEquals(0, running.await());
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("terminating") && l.contains("workers")), env.log.errors.toString());
        assertFalse(env.sqs.queueExists(env.workerQueue), "the queues are deleted, so the workers end on their own (0021)");
    }

    @Test
    void theHeartbeatGoesOnWhileTheShutdownWaitsForAResult() {
        startOnEc2(2);
        startTask("http://x/a.png\n", 1);
        markForShutdown();
        waitUntilShuttingDown();

        Instant later = env.clockNow.plusSeconds(600);
        env.clockNow = later;

        waitUntil(() -> later.toString().equals(tag(Instances.HEARTBEAT)));
        assertFalse(running.ended());
        assertEquals("shutting-down", tag(Instances.STATUS), "the heartbeat round never overwrites the status");
    }

    @Test
    void theScalingThreadLaunchesNoWorkerAfterTheWorkersWereTerminated() {
        startOnEc2(2);
        markForShutdown();
        assertEquals(0, running.await());
        int launches = env.ec2.runRequests.size();
        ManagerTestEnvironment.pause(100);
        assertEquals(launches, env.ec2.runRequests.size());
    }

    // ---- 4.4: no clients

    private Instant start() {
        return env.clockNow;
    }

    @Test
    void aManagerThatHadNoTaskSinceItsStartupShutsDownAfterFiveMinutes() {
        env.noClientsTime = Duration.ofMinutes(5);
        startOnEc2(2);
        Instant started = start();

        env.clockNow = started.plus(Duration.ofMinutes(5)).minusSeconds(1);
        ManagerTestEnvironment.pause(150);
        assertFalse(running.ended(), "4 minutes and 59 seconds are not enough");

        env.clockNow = started.plus(Duration.ofMinutes(5));
        assertEquals(0, running.await());
        assertTrue(env.log.infos.stream().anyMatch(l -> l.contains("no clients")), env.log.infos.toString());
        assertEquals("shutting-down", tag(Instances.STATUS));
        assertFalse(env.sqs.queueExists(env.workerQueue));
    }

    @Test
    void theFiveMinutesAreCountedFromTheEndOfTheLastTask() {
        env.noClientsTime = Duration.ofMinutes(5);
        startOnEc2(2);
        Instant started = start();
        env.clockNow = started.plus(Duration.ofMinutes(4));          // 4 minutes with no task: nothing yet
        ManagerTestEnvironment.pause(100);
        Started task = startTask("http://x/a.png\n", 1);
        List<ImageTask> imageTasks = env.takeImageTasks();
        env.clockNow = started.plus(Duration.ofMinutes(6));           // the task ends 2 minutes later
        sendResult(imageTasks.get(0));
        env.awaitDone(task.responseQueue());
        ManagerTestEnvironment.pause(100);                            // the task has ended: the done message is sent before it ends

        env.clockNow = started.plus(Duration.ofMinutes(11)).minusSeconds(1);   // 4 minutes 59 seconds after the end
        ManagerTestEnvironment.pause(150);
        assertFalse(running.ended(), "the count started again at the end of the task");

        env.clockNow = started.plus(Duration.ofMinutes(11));
        assertEquals(0, running.await());
    }

    @Test
    void aManagerWithATaskNeverShutsDownForNoClients() {
        env.noClientsTime = Duration.ofMinutes(5);
        startOnEc2(2);
        Instant started = start();
        startTask("http://x/a.png\n", 1);

        env.clockNow = started.plus(Duration.ofHours(3));
        ManagerTestEnvironment.pause(200);

        assertFalse(running.ended());
    }

    @Test
    void aManagerThatIsAlreadyShuttingDownIsNotAskedAgainByAnotherTrigger() {
        env.noClientsTime = Duration.ofMinutes(5);
        startOnEc2(2);
        Instant started = start();
        startTask("http://x/a.png\n", 1);
        markForShutdown();
        waitUntilShuttingDown();
        env.clockNow = started.plus(Duration.ofHours(3));
        ManagerTestEnvironment.pause(150);

        assertEquals(1, env.log.infos.stream().filter(l -> l.contains("the manager shuts down")).count(), env.log.infos.toString());
        List<String> triggers = new ArrayList<>(env.log.infos.stream().filter(l -> l.contains("trigger")).toList());
        assertTrue(triggers.size() <= 1, triggers.toString());
    }
}
