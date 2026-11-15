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
                settings, MANAGER, workerFilesN, log);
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
    void itNeverScalesDown() {
        messages(2);
        managerAndOthers(0);
        ownWorkers(4, "running");   // k = 4, target = 1: no worker is touched here (item 10)
        scaler(9, 12).run();
        assertTrue(ec2.runRequests.isEmpty());
        assertTrue(ec2.terminateRequests.isEmpty());
        assertTrue(ec2.stopRequests.isEmpty());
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
                workerQueue, resultsQueue, false), script);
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
