package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeEc2;
import dsp.ocr.common.Instances;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;

/**
 * Task 3.2 of scaling-and-lifecycle (0002, 0008): the worker's watch on its manager's heartbeat, a round at a time on
 * {@code FakeEc2}, with no thread and no clock. The first read only sets the value; three reads in a row with no change
 * after it make the manager dead; an instance that has ended is dead at once; a failed read counts nothing.
 */
class ManagerWatchTest {
    private final FakeEc2 ec2 = new FakeEc2();
    private final List<String> dead = new ArrayList<>();
    private String manager;
    private ManagerWatch watch;

    @BeforeEach
    void setUp() {
        manager = ec2.add("running", Map.of(Instances.ROLE, "manager", Instances.HEARTBEAT, "t0",
                Instances.STATUS, "active"));
        watch = new ManagerWatch(new Instances(ec2), manager, dead::add);
    }

    private void heartbeat(String value) {
        new Instances(ec2).tag(manager, Map.of(Instances.HEARTBEAT, value));
    }

    @Test
    void aHeartbeatThatChangesEveryReadIsNeverDead() {
        for (int i = 0; i < 20; i++) {
            heartbeat("t" + i);
            watch.run();
        }
        assertTrue(dead.isEmpty());
    }

    @Test
    void theFirstReadOnlySetsTheValueAndThreeReadsWithNoChangeAfterItMakeTheManagerDead() {
        watch.run();          // sets "t0"
        watch.run();          // no change: 1
        watch.run();          // no change: 2
        assertTrue(dead.isEmpty());
        watch.run();          // no change: 3
        assertEquals(1, dead.size());
        assertTrue(dead.get(0).contains(manager), dead.get(0));
    }

    @Test
    void aChangeResetsTheCount() {
        watch.run();
        watch.run();
        watch.run();          // 2 reads with no change
        heartbeat("t1");
        watch.run();          // changed: reset
        watch.run();          // 1
        watch.run();          // 2
        assertTrue(dead.isEmpty());
        watch.run();          // 3
        assertEquals(1, dead.size());
    }

    @Test
    void theManagerIsReadByItsInstanceId() {
        watch.run();
        assertEquals(1, ec2.describeRequests.size());
        assertEquals(List.of(manager), ec2.describeRequests.get(0).instanceIds());
    }

    @Test
    void aManagerInstanceThatEc2NoLongerListsIsDeadAtOnce() {
        ManagerWatch missing = new ManagerWatch(new Instances(ec2), "i-0000000000000dead", dead::add);
        missing.run();
        assertEquals(1, dead.size());
        assertTrue(dead.get(0).contains("i-0000000000000dead"), dead.get(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"shutting-down", "terminated", "stopping", "stopped"})
    void anInstanceThatHasEndedIsDeadAtTheFirstRead(String state) {
        ec2.setState(manager, state);
        watch.run();
        assertEquals(1, dead.size());
        assertTrue(dead.get(0).contains(state), dead.get(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {"pending", "running"})
    void aPendingOrRunningInstanceIsJudgedByItsHeartbeat(String state) {
        ec2.setState(manager, state);
        watch.run();
        assertTrue(dead.isEmpty());
    }

    @Test
    void theStatusShuttingDownInTheTagIsNotDeadWhileTheHeartbeatGoesOn() {
        new Instances(ec2).tag(manager, Map.of(Instances.STATUS, "shutting-down"));
        for (int i = 1; i <= 10; i++) {
            heartbeat("t" + i);
            watch.run();
        }
        assertTrue(dead.isEmpty());
    }

    @Test
    void aFailedReadIsNotAMissAndItsFailureReachesTheCaller() {
        watch.run();          // sets the value
        watch.run();          // 1
        watch.run();          // 2
        ec2.failNext("describeInstances", Ec2Exception.builder().message("server error").build());
        assertThrows(Ec2Exception.class, watch::run);
        assertTrue(dead.isEmpty());
        watch.run();          // 3: the failed read counted nothing, so this one is the third
        assertEquals(1, dead.size());
    }

    @Test
    void aMissingInstanceThatEc2ReportsAsNotFoundIsDead() {
        software.amazon.awssdk.awscore.exception.AwsErrorDetails details =
                software.amazon.awssdk.awscore.exception.AwsErrorDetails.builder().errorCode("InvalidInstanceID.NotFound").build();
        ec2.failNext("describeInstances", (Ec2Exception) Ec2Exception.builder().message("gone").awsErrorDetails(details).build());
        watch.run();
        assertEquals(1, dead.size());
    }

    @Test
    void theDeathIsReportedOnceWhateverTheNumberOfLaterRounds() {
        ec2.setState(manager, "terminated");
        watch.run();
        watch.run();
        watch.run();
        assertEquals(1, dead.size());
    }

    @Test
    void aManagerWithNoHeartbeatTagCountsAsAValueThatDoesNotChange() {
        String bare = ec2.add("running", Map.of(Instances.ROLE, "manager"));
        ManagerWatch noTag = new ManagerWatch(new Instances(ec2), bare, dead::add);
        noTag.run();
        noTag.run();
        noTag.run();
        assertTrue(dead.isEmpty());
        noTag.run();
        assertEquals(1, dead.size());
    }
}
