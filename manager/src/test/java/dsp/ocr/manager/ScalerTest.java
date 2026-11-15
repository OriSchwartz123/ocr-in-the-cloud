package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeEc2;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.RecordingLog;
import dsp.ocr.common.Settings;
import dsp.ocr.common.UserData;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;

/** Task 4.5 (0003, design D8): the target number of workers, and the launches by it, on the fakes. */
class ScalerTest {
    private static final UUID MANAGER = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final String INSTANCE = "i-0abc123def4567890";
    private static final UUID OTHER_MANAGER = UUID.fromString("00000000-0000-0000-0000-0000000000bb");

    private final FakeSqs sqs = new FakeSqs();
    private final FakeEc2 ec2 = new FakeEc2();
    private final RecordingLog log = new RecordingLog();
    private final Queues queues = new Queues(sqs);
    private final QueueNames names = new QueueNames("dsp-ocr-test-m1");
    private final String workerQueue = queues.createWorkerQueue(names.worker(MANAGER));
    private final String resultsQueue = queues.createQueue(names.results(MANAGER));

    private Scaler scaler(int cap, int workerFilesN) {
        Settings settings = new Settings("us-east-1", "bucket", "ami-1", "t3.small", "t3.micro", cap);
        Instances instances = new Instances(ec2);
        return new Scaler(queues, workerQueue, resultsQueue, instances, new Launcher(ec2, instances, settings, Map.of()),
                settings, MANAGER, INSTANCE, workerFilesN, log);
    }

    private void messages(int count) {
        for (int i = 0; i < count; i++) {
            queues.send(workerQueue, new ImageTask(UUID.randomUUID(), i + 1, "http://x/" + i + ".png"));
        }
    }

    private void managerAndOthers(int others) {
        ec2.add("running", Map.of(Instances.ROLE, "manager", Instances.MANAGER_ID, MANAGER.toString()));
        for (int i = 0; i < others; i++) {
            ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, OTHER_MANAGER.toString()));
        }
    }

    private void ownWorkers(int count, String state) {
        for (int i = 0; i < count; i++) {
            ec2.add(state, Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, MANAGER.toString()));
        }
    }

    // ---- the three scenarios of "The manager's target number of workers"

    @Test
    void belowEveryCapItLaunchesCeilOfMessagesOverN() {
        messages(24);
        managerAndOthers(5);   // 6 instances: 3 free under the cap of 9
        scaler(9, 12).run();
        assertEquals(2, ec2.runRequests.size());
    }

    @Test
    void limitedByThePerManagerWorkerCap() {
        messages(24);
        managerAndOthers(0);   // 8 free slots; the cap of a manager is 9 - 3 = 6
        scaler(9, 1).run();
        assertEquals(6, ec2.runRequests.size());
    }

    @Test
    void limitedByTheFreeSlots() {
        messages(24);
        managerAndOthers(6);   // 7 instances
        ownWorkers(1, "running");   // 8 instances: one free slot, k = 1
        scaler(9, 1).run();
        assertEquals(1, ec2.runRequests.size());
    }

    // ---- the counts

    @Test
    void theMessagesInFlightAreCountedWithTheWaitingOnes() {
        messages(10);
        for (int i = 0; i < 4; i++) {
            queues.receive(workerQueue, ImageTask.class);   // 4 in flight, 6 waiting
        }
        managerAndOthers(0);
        scaler(9, 1).run();
        assertEquals(6, ec2.runRequests.size());   // min(10, 6, 0 + 8): 10 counted, as 6 + 4
    }

    @Test
    void theInFlightMessagesAloneStillCount() {
        messages(10);
        for (int i = 0; i < 10; i++) {
            queues.receive(workerQueue, ImageTask.class);   // all 10 in flight, none waiting
        }
        managerAndOthers(0);
        scaler(9, 5).run();
        assertEquals(2, ec2.runRequests.size());   // ceil(10 / 5)
    }

    @Test
    void mIsTheCeilingNotTheFloor() {
        messages(13);
        managerAndOthers(0);
        scaler(9, 12).run();
        assertEquals(2, ec2.runRequests.size());
    }

    @Test
    void noMessagesLaunchNothing() {
        managerAndOthers(0);
        scaler(9, 12).run();
        assertTrue(ec2.runRequests.isEmpty());
    }

    @Test
    void kCountsAStoppedWorkerOfThisManagerAndNotAWorkerOfAnother() {
        messages(24);
        managerAndOthers(1);          // a worker of another manager: not k
        ownWorkers(1, "stopped");     // a stopped worker of this one: k = 1, and it holds a place
        scaler(9, 12).run();          // m = 2, k = 1: one launch
        assertEquals(1, ec2.runRequests.size());
    }

    @Test
    void aTerminatedWorkerIsNotCounted() {
        messages(24);
        managerAndOthers(0);
        ownWorkers(1, "terminated");
        scaler(9, 12).run();
        assertEquals(2, ec2.runRequests.size());
    }

    @Test
    void oneRoundThatIsOverNeverShutsAWorkerDown() {
        messages(2);
        managerAndOthers(0);
        ownWorkers(4, "running");   // k = 4, target = 1: over, but one round is not a sustained period
        scaler(9, 12).run();
        assertTrue(ec2.runRequests.isEmpty());
        assertTrue(ec2.terminateRequests.isEmpty());
        assertTrue(ec2.stopRequests.isEmpty());
    }

    // ---- scale-down with hysteresis (0003, "Scale-down"; the scenarios of "Scale-down with hysteresis")

    private void rounds(Scaler scaler, int count) {
        for (int i = 0; i < count; i++) {
            scaler.run();
        }
    }

    private void drain() {
        while (true) {
            var received = queues.receive(workerQueue, ImageTask.class);
            if (received.isEmpty()) {
                return;
            }
            queues.delete(workerQueue, received.get().receiptHandle());
        }
    }

    private long terminatedWorkers() {
        return ec2.terminateRequests.stream().mapToLong(r -> r.instanceIds().size()).sum();
    }

    @Test
    void threeRoundsOverShutOneWorkerDownAfterTheThirdAndNotBefore() {
        managerAndOthers(0);
        ownWorkers(3, "running");   // an empty queue: target 0, k = 3
        Scaler scaler = scaler(9, 12);
        rounds(scaler, 2);
        assertEquals(0, terminatedWorkers());
        scaler.run();
        assertEquals(1, terminatedWorkers());
        assertEquals(1, ec2.terminateRequests.size());
        assertTrue(ec2.stopRequests.isEmpty(), "the system terminates and never stops");
        assertEquals(2, new Instances(ec2).workersOf(MANAGER.toString()).size());
    }

    @Test
    void theCountStartsAgainAfterAShutdownAndTheManagerKeepsOneWorker() {
        managerAndOthers(0);
        ownWorkers(3, "running");
        Scaler scaler = scaler(9, 12);
        rounds(scaler, 3);
        assertEquals(1, terminatedWorkers());
        rounds(scaler, 2);                        // 2 workers: k - target = 2 > 1, but only 2 rounds since the last shutdown
        assertEquals(1, terminatedWorkers());
        scaler.run();
        assertEquals(2, terminatedWorkers());     // 1 worker left: the margin
        rounds(scaler, 30);
        assertEquals(2, terminatedWorkers());
        assertEquals(1, new Instances(ec2).workersOf(MANAGER.toString()).size());
    }

    @Test
    void aRoundThatIsNotOverResetsTheCount() {
        managerAndOthers(0);
        ownWorkers(3, "running");
        Scaler scaler = scaler(9, 12);
        rounds(scaler, 2);                        // over twice
        messages(24);                             // m = 2: k - target = 1, not over
        scaler.run();
        assertEquals(0, terminatedWorkers());
        drain();
        rounds(scaler, 2);                        // over again, but the count started from 0
        assertEquals(0, terminatedWorkers());
        scaler.run();
        assertEquals(1, terminatedWorkers());
    }

    @Test
    void aRoundThatLaunchesNeverCountsTowardAShutdown() {
        managerAndOthers(0);
        ownWorkers(3, "running");
        Scaler scaler = scaler(9, 1);
        rounds(scaler, 2);                        // over twice
        messages(6);                              // m = 6 (capped at 6): target 6 > k = 3: a launch round
        scaler.run();
        assertEquals(3, ec2.runRequests.size());
        assertEquals(0, terminatedWorkers());
        drain();
        rounds(scaler, 2);
        assertEquals(0, terminatedWorkers());
    }

    @Test
    void aWorkerAtTheTargetOrOneAboveItIsNeverShutDown() {
        messages(12);                             // m = 1
        managerAndOthers(0);
        ownWorkers(2, "running");                 // k = 2, target = 1: k - target = 1 = the margin, not over
        rounds(scaler(9, 12), 20);
        assertEquals(0, terminatedWorkers());
    }

    @Test
    void aFailedTerminationIsThrownToThePeriodicTaskAndTheCountStartsAgain() {
        managerAndOthers(0);
        ownWorkers(3, "running");
        Scaler scaler = scaler(9, 12);
        rounds(scaler, 2);
        ec2.failNext("terminateInstances", Ec2Exception.builder().message("server error").build());
        assertThrows(Ec2Exception.class, scaler::run);   // the third round: the call failed, no worker ended
        assertEquals(0, terminatedWorkers());
        assertEquals(3, new Instances(ec2).workersOf(MANAGER.toString()).size());
        rounds(scaler, 2);                               // the count started again from 0: two rounds are not enough
        assertEquals(0, terminatedWorkers());
        scaler.run();
        assertEquals(1, terminatedWorkers());
        assertEquals(2, new Instances(ec2).workersOf(MANAGER.toString()).size());
    }

    // ---- which worker is shut down (the scenarios of "Which worker is shut down")

    @Test
    void aStoppedWorkerIsTheOneShutDown() {
        managerAndOthers(0);
        ownWorkers(1, "running");
        String stopped = ec2.add("stopped", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, MANAGER.toString()));
        ownWorkers(1, "running");
        rounds(scaler(9, 12), 3);
        assertEquals(java.util.List.of(stopped), ec2.terminateRequests.get(0).instanceIds());
    }

    @Test
    void amongRunningWorkersTheOneLaunchedLastIsTheOneShutDown() {
        managerAndOthers(0);
        ec2.setClock(java.time.Clock.fixed(java.time.Instant.parse("2026-11-15T10:00:00Z"), java.time.ZoneOffset.UTC));
        String first = ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, MANAGER.toString()));
        ec2.setClock(java.time.Clock.fixed(java.time.Instant.parse("2026-11-15T10:05:00Z"), java.time.ZoneOffset.UTC));
        String last = ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, MANAGER.toString()));
        ec2.setClock(java.time.Clock.fixed(java.time.Instant.parse("2026-11-15T10:02:00Z"), java.time.ZoneOffset.UTC));
        String middle = ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, MANAGER.toString()));
        rounds(scaler(9, 12), 3);
        assertEquals(java.util.List.of(last), ec2.terminateRequests.get(0).instanceIds());
        assertEquals("running", ec2.stateOf(first));
        assertEquals("running", ec2.stateOf(middle));
    }

    @Test
    void aWorkerOfAnotherManagerIsNeverShutDown() {
        managerAndOthers(3);
        ownWorkers(2, "running");
        rounds(scaler(9, 12), 30);
        assertEquals(1, terminatedWorkers());
        ec2.terminateRequests.get(0).instanceIds().forEach(id ->
                assertEquals(MANAGER.toString(), ec2.tagsOf(id).get(Instances.MANAGER_ID)));
    }

    // ---- a worker that is shutting down (the scenarios of "A worker that is shutting down"; Q15)

    @Test
    void aShuttingDownWorkerIsNotCountedInTheScaleDownsK() {
        managerAndOthers(0);
        ownWorkers(1, "running");
        ownWorkers(1, "shutting-down");           // k for the scale-down = 1: k - target = 1, not over
        rounds(scaler(9, 12), 10);
        assertEquals(0, terminatedWorkers());
    }

    @Test
    void aStoppingWorkerIsStillCountedInTheScaleDownsK() {
        managerAndOthers(0);
        ownWorkers(1, "running");
        ownWorkers(1, "stopping");                // not excluded: k = 2, k - target = 2 > 1
        rounds(scaler(9, 12), 3);
        assertEquals(1, terminatedWorkers());
    }

    @Test
    void aShuttingDownWorkerStillHoldsItsSlotAgainstTheGlobalCap() {
        messages(24);                             // m = 2
        managerAndOthers(1);                      // this manager, and a worker of another manager
        ec2.add("running", Map.of(Instances.ROLE, "manager", Instances.MANAGER_ID, OTHER_MANAGER.toString()));
        ownWorkers(1, "shutting-down");           // 4 instances = the cap of 4: no free slot
        scaler(4, 12).run();
        assertTrue(ec2.runRequests.isEmpty(), "no worker is launched into the slot of the one that is shutting down");
        assertEquals(4, new Instances(ec2).system().size());
    }

    @Test
    void aShuttingDownWorkerIsStillCountedInTheScaleUpsK() {
        messages(24);                             // m = 2, per-manager cap 2 with a global cap of 5
        managerAndOthers(1);                      // 2 instances
        ownWorkers(1, "running");
        String ending = ec2.add("shutting-down", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, MANAGER.toString()));
        // 4 instances, 1 free slot, k = 2 with the one that is shutting down: target = min(2, 2, 3) = 2 = k, no launch
        Scaler scaler = scaler(5, 12);
        scaler.run();
        assertTrue(ec2.runRequests.isEmpty());
        ec2.setState(ending, "terminated");       // the slot is free only now
        scaler.run();
        assertEquals(1, ec2.runRequests.size());
    }

    // ---- what is launched

    @Test
    void aWorkerIsLaunchedWithItsManagerIdItsQueuesAndTheWorkerType() {
        messages(1);
        managerAndOthers(0);
        scaler(9, 12).run();
        var request = ec2.runRequests.get(0);
        assertEquals("t3.micro", request.instanceTypeAsString());
        // The workers do the OCR for minutes and never earn credits in so short a life: unlimited (0024, task 8.4).
        assertEquals("unlimited", request.creditSpecification().cpuCredits());
        Map<String, String> tags = new java.util.HashMap<>();
        request.tagSpecifications().get(0).tags().forEach(t -> tags.put(t.key(), t.value()));
        assertEquals("worker", tags.get(Instances.ROLE));
        assertEquals(MANAGER.toString(), tags.get(Instances.MANAGER_ID));
        String script = new String(Base64.getDecoder().decode(request.userData()), StandardCharsets.UTF_8);
        assertEquals(UserData.forWorker(new Settings("us-east-1", "bucket", "ami-1", "t3.small", "t3.micro", 9),
                workerQueue, resultsQueue, INSTANCE, false), script);
    }

    @Test
    void everyLaunchCountsAgain() {
        messages(24);
        managerAndOthers(0);
        scaler(9, 1).run();
        assertEquals(6, ec2.runRequests.size());
        // one count for k, one for the free slots, and one for each launch
        assertEquals(2 + 6, ec2.describeRequests.size());
    }

    // ---- failures

    @Test
    void aFailedLaunchIsTriedAgainAtTheNextRound() {
        messages(24);
        managerAndOthers(0);
        ec2.failNext("runInstances", Ec2Exception.builder().message("InsufficientInstanceCapacity").build());
        Scaler scaler = scaler(9, 12);
        assertThrows(Ec2Exception.class, scaler::run);   // the round of the periodic task logs it and goes on
        assertEquals(0, ec2.runRequests.size());
        scaler.run();
        assertEquals(2, ec2.runRequests.size());
    }

    @Test
    void theCapReachedInTheMiddleEndsTheRoundWithoutAnError() {
        messages(24);
        managerAndOthers(0);
        // Another manager takes the free places right after this one's first launch: the launcher refuses the second.
        ec2.afterRun(request -> {
            for (int i = 0; i < 8; i++) {
                ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, OTHER_MANAGER.toString()));
            }
        });
        scaler(9, 1).run();
        assertEquals(1, ec2.runRequests.size());
        assertTrue(log.anyContains("cap"), log.all());
    }

    @Test
    void aFailedCountOfTheQueueReachesThePeriodicTask() {
        managerAndOthers(0);
        sqs.failNext("getQueueAttributes", software.amazon.awssdk.core.exception.SdkClientException.create("no route"));
        assertThrows(software.amazon.awssdk.core.exception.SdkClientException.class, () -> scaler(9, 12).run());
        assertTrue(ec2.runRequests.isEmpty());
    }
}
