package dsp.ocr.manager;

import static dsp.ocr.manager.ManagerTestEnvironment.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsFailures;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.Instances;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Tasks 4.3, 4.4 and 4.5 of ec2-deployment: a manager that runs on EC2 (no {@code environment} argument), on {@code FakeSqs}
 * and {@code FakeEc2}: its tags at startup and the number of clients (0002), its heartbeat thread (0002) and its scaling
 * thread (0003, design D8). The rules of the target number of workers are in {@code ScalerTest}; here is the thread around it.
 */
class ManagerEc2Test {
    private static final Set<String> OWN_KEYS = Set.of(Instances.MANAGER_ID, Instances.CLIENTS, Instances.CAPACITY,
            Instances.STATUS, Instances.HEARTBEAT);

    private final ManagerTestEnvironment env = new ManagerTestEnvironment();
    private ManagerTestEnvironment.Running running;
    private String instance;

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
    private void launchedByTheClient() {
        instance = env.ec2.add("running", Map.of(Instances.ROLE, Instances.ROLE_MANAGER, Instances.STATUS, "starting",
                Instances.CLIENTS, "1", Instances.CAPACITY, "2", Instances.HEARTBEAT, "2026-11-14T09:59:00Z"));
        env.instanceId = instance;
    }

    private void startOnEc2(int managerClientsN) {
        launchedByTheClient();
        env.prepareQueues();
        running = env.new Running(true, managerClientsN);
        waitUntil(() -> "active".equals(env.ec2.tagsOf(instance).get(Instances.STATUS)));
    }

    private String tag(String key) {
        return env.ec2.tagsOf(instance).get(key);
    }

    private void sendImageTasks(int count) {
        for (int i = 0; i < count; i++) {
            env.queues.send(env.workerQueue, new ImageTask(UUID.randomUUID(), i + 1, "http://x/" + i + ".png"));
        }
    }

    private static String lines(int count) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < count; i++) {
            text.append("http://x/").append(i).append(".png\n");
        }
        return text.toString();
    }

    // ---- 4.3: the tags at startup and the number of clients

    @Test
    void afterStartupTheInstanceHasTheTagsOfAnActiveManagerWithNoClient() {
        startOnEc2(2);

        assertEquals("manager", tag(Instances.ROLE));
        assertEquals(ManagerTestEnvironment.MANAGER_ID.toString(), tag(Instances.MANAGER_ID));
        assertEquals("0", tag(Instances.CLIENTS));
        assertEquals("2", tag(Instances.CAPACITY));
        assertEquals("active", tag(Instances.STATUS));
        assertEquals(env.clockNow.toString(), tag(Instances.HEARTBEAT), "the time of the manager's own clock");
    }

    @Test
    void aReceivedTaskMakesTheNumberOfClientsOneAndItsEndMakesItZeroAgain() {
        startOnEc2(2);
        env.playWorker();

        String response = env.sendNewTask(env.uploadInput("http://x/a.png\n"));
        env.awaitDone(response);

        // The played worker answers at once, so the 1 may be gone by the time of a read: the writes themselves are the record.
        waitUntil(() -> "0".equals(tag(Instances.CLIENTS)));
        assertTrue(env.ec2.tagRequests.stream().anyMatch(r -> r.tags().stream()
                .anyMatch(t -> t.key().equals(Instances.CLIENTS) && t.value().equals("1"))), "the number of clients was 1 while the task ran");
    }

    @Test
    void theManagerWritesOnlyItsFiveKeysAndNeverTheMarkedForShutdownKey() {
        startOnEc2(2);
        env.playWorker();
        env.awaitDone(env.sendNewTask(env.uploadInput("http://x/a.png\n")));
        waitUntil(() -> "0".equals(tag(Instances.CLIENTS)));

        assertFalse(env.ec2.tagRequests.isEmpty());
        env.ec2.tagRequests.forEach(request -> request.tags().forEach(t -> assertTrue(OWN_KEYS.contains(t.key()), t.key())));
    }

    @Test
    void aFailedWriteOfTheStartupTagsExitsWithStatus1AndDeletesTheTwoQueuesOfTheManager() {
        launchedByTheClient();
        env.prepareQueues();
        env.ec2.failNext("createTags", AwsFailures.network());

        assertEquals(1, Manager.run(env.ec2Arguments(2), env.err, env.environment()));

        assertTrue(env.errText().contains("writing the tags"), env.errText());
        assertFalse(env.sqs.queueExists(env.workerQueue), "the worker queue is deleted");
        assertFalse(env.sqs.queueExists(env.resultsQueue), "the results queue is deleted");
    }

    // ---- 4.4: the heartbeat thread

    @Test
    void theHeartbeatIsTheClockTimeOfTheManagerAndFollowsItBetweenRounds() {
        env.heartbeatInterval = Duration.ofMillis(20);
        startOnEc2(2);

        env.clockNow = env.clockNow.plusSeconds(30);
        waitUntil(() -> env.clockNow.toString().equals(tag(Instances.HEARTBEAT)));
        env.clockNow = env.clockNow.plusSeconds(30);
        waitUntil(() -> env.clockNow.toString().equals(tag(Instances.HEARTBEAT)));
    }

    @Test
    void aRoundThatFailsIsLoggedAndTheNextRoundRuns() {
        env.heartbeatInterval = Duration.ofMillis(20);
        startOnEc2(2);

        env.ec2.failNext("createTags", AwsFailures.network());
        waitUntil(() -> env.log.errors.stream().anyMatch(e -> e.contains("heartbeat: a round failed")));
        env.clockNow = env.clockNow.plusSeconds(30);

        waitUntil(() -> env.clockNow.toString().equals(tag(Instances.HEARTBEAT)));
        assertFalse(running.ended(), "a failure that may succeed later does not stop the manager");
    }

    @Test
    void unauthorizedOperationStopsTheManagerWithStatus1() {
        env.heartbeatInterval = Duration.ofMillis(20);
        startOnEc2(2);

        env.ec2.failNext("createTags", AwsFailures.withCode("UnauthorizedOperation"));

        assertEquals(1, running.await());
        assertTrue(env.log.anyContains("the manager stops"), env.log.all());
    }

    // ---- 4.5: the scaling thread

    @Test
    void aNewTaskLaunchesTheWorkersAtOnceWithoutWaitingForTheInterval() {
        startOnEc2(2); // the scaling interval is one hour: only a request makes a round

        env.sendNewTask(env.uploadInput(lines(12))); // worker.files.n is 5: m = ceil(12 / 5) = 3

        waitUntil(() -> env.ec2.runRequests.size() == 3);
        assertEquals(3, new Instances(env.ec2).workersOf(ManagerTestEnvironment.MANAGER_ID.toString()).size());
    }

    @Test
    void thePeriodicRoundLaunchesWithoutAnyNewTask() {
        env.scalingInterval = Duration.ofMillis(30);
        startOnEc2(2);

        sendImageTasks(6); // two workers, and nothing else asks for a round

        waitUntil(() -> env.ec2.runRequests.size() == 2);
    }

    @Test
    void aFailedLaunchIsLoggedTheManagerGoesOnAndTheNextRoundLaunches() {
        env.scalingInterval = Duration.ofMillis(30);
        startOnEc2(2);
        env.ec2.failNext("runInstances", AwsFailures.network());

        sendImageTasks(5);

        waitUntil(() -> env.log.errors.stream().anyMatch(e -> e.contains("scaling: a round failed")));
        waitUntil(() -> env.ec2.runRequests.size() == 1);
        assertFalse(running.ended());
    }

    @Test
    void aStoppedWorkerOfThisManagerHoldsItsPlaceAndAWorkerOfAnotherManagerDoesNot() {
        env.scalingInterval = Duration.ofMillis(30);
        startOnEc2(2);
        env.ec2.add("stopped", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID,
                ManagerTestEnvironment.MANAGER_ID.toString()));
        env.ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, UUID.randomUUID().toString()));

        sendImageTasks(10); // m = 2, k = 1 (the stopped one of this manager): one launch

        waitUntil(() -> env.ec2.runRequests.size() == 1);
        ManagerTestEnvironment.pause(150);
        assertEquals(1, env.ec2.runRequests.size());
    }
}
