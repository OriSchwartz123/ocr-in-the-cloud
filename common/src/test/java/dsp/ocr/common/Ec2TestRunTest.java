package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Task 2.7 (design D9; rules 1–3 of the change): the safety of the tests that launch instances, on the fakes. */
class Ec2TestRunTest {
    private final FakeEc2 home = new FakeEc2();
    private final FakeEc2 west = new FakeEc2();
    private final List<Duration> pauses = new ArrayList<>();

    private Ec2TestRun run(Ec2TestRun.Pause onPause) {
        return new Ec2TestRun("run-1", home, Map.of("us-east-1", home, "us-west-2", west), d -> {
            pauses.add(d);
            onPause.pause(d);
        }, Duration.ofSeconds(60));
    }

    private Ec2TestRun run() {
        return run(d -> { });
    }

    private static Map<String, String> runTagged(String managerId) {
        return Map.of(Instances.ROLE, "manager", Instances.TEST_RUN, "run-1", Instances.MANAGER_ID, managerId);
    }

    // ---- rule 1: at most 4 instances at any moment (scaling-and-lifecycle; it was 2 in ec2-deployment)

    @Test
    void theRunTagIsTheRunId() {
        assertEquals(Map.of(Instances.TEST_RUN, "run-1"), run().tags());
    }

    @Test
    void theLimitIsFour() {
        assertEquals(4, Ec2TestRun.MAX_INSTANCES_IN_A_TEST);
    }

    @Test
    void fourInstancesInAnEmptyRegionAreAllowed() {
        assertDoesNotThrow(() -> run().checkBeforeLaunch(4));
    }

    @Test
    void moreThanFourPlannedInstancesAreRefused() {
        assertThrows(IllegalStateException.class, () -> run().checkBeforeLaunch(5));
    }

    @Test
    void anyOtherInstanceInTheRegionMakesAFourInstanceTestRefuse() {
        home.add("running", Map.of("Name", "somebody else's, with no tag of the system"));
        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> run().checkBeforeLaunch(4));
        assertTrue(refused.getMessage().contains("1"), refused.getMessage());
        assertDoesNotThrow(() -> run().checkBeforeLaunch(3));
    }

    @Test
    void aStoppedInstanceCountsAndATerminatedOneDoesNot() {
        home.add("terminated", Map.of());
        assertDoesNotThrow(() -> run().checkBeforeLaunch(4));
        home.add("stopped", Map.of());
        assertThrows(IllegalStateException.class, () -> run().checkBeforeLaunch(4));
    }

    // ---- rule 2: terminate, never stop, by the run's tag and by the manager ID

    @Test
    void theRunsManagerAndItsWorkersAreTerminatedAndNothingElse() {
        String manager = home.add("running", runTagged("m1"));
        String worker = home.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m1"));
        String otherWorker = home.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m2"));
        String foreign = home.add("running", Map.of(Instances.ROLE, "manager", Instances.TEST_RUN, "another-run"));
        run().terminateAll();
        assertEquals("terminated", home.stateOf(manager));
        assertEquals("terminated", home.stateOf(worker));
        assertEquals("running", home.stateOf(otherWorker));
        assertEquals("running", home.stateOf(foreign));
        assertTrue(home.stopRequests.isEmpty());
    }

    @Test
    void terminateWaitsUntilTheInstancesAreTerminated() {
        home.setTerminationState("shutting-down");
        String manager = home.add("running", runTagged("m1"));
        run(d -> home.setState(manager, "terminated")).terminateAll();
        assertEquals(1, pauses.size());
        assertEquals("terminated", home.stateOf(manager));
    }

    @Test
    void anInstanceThatNeverEndsFailsTheRunAfterTheTimeout() {
        home.setTerminationState("shutting-down");
        home.add("running", runTagged("m1"));
        AssertionError error = assertThrows(AssertionError.class, () -> run().terminateAll());
        assertTrue(error.getMessage().contains("shutting-down"), error.getMessage());
        assertEquals(6, pauses.size());   // 60 seconds in pauses of 10
    }

    @Test
    void nothingToTerminateMakesNoCall() {
        run().terminateAll();
        assertTrue(home.terminateRequests.isEmpty());
        assertTrue(pauses.isEmpty());
    }

    @Test
    void anInstanceThatIsAlreadyTerminatedIsNotTerminatedAgain() {
        home.add("terminated", runTagged("m1"));
        run().terminateAll();
        assertTrue(home.terminateRequests.isEmpty());
    }

    // ---- rule 3: the leftovers check, in both regions

    @Test
    void nothingLeftPasses() {
        home.add("terminated", runTagged("m1"));
        home.add("running", Map.of("Name", "somebody else's"));
        assertDoesNotThrow(() -> run().checkLeftovers());
    }

    @Test
    void anInstanceOfTheRunInAnyStateButTerminatedFailsTheCheck() {
        for (String state : new String[] {"pending", "running", "shutting-down", "stopping", "stopped"}) {
            FakeEc2 ec2 = new FakeEc2();
            ec2.add(state, runTagged("m1"));
            Ec2TestRun run = new Ec2TestRun("run-1", ec2, Map.of("us-east-1", ec2), d -> { }, Duration.ofSeconds(60));
            AssertionError error = assertThrows(AssertionError.class, run::checkLeftovers, state);
            assertTrue(error.getMessage().contains(state), error.getMessage());
        }
    }

    @Test
    void aWorkerOfTheRunsManagerFailsTheCheckEvenWithoutTheRunTag() {
        home.add("terminated", runTagged("m1"));
        home.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m1"));
        AssertionError error = assertThrows(AssertionError.class, () -> run().checkLeftovers());
        assertTrue(error.getMessage().contains("us-east-1"), error.getMessage());
    }

    @Test
    void theOtherRegionIsCheckedToo() {
        west.add("running", runTagged("m1"));
        AssertionError error = assertThrows(AssertionError.class, () -> run().checkLeftovers());
        assertTrue(error.getMessage().contains("us-west-2"), error.getMessage());
    }

    @Test
    void bothRegionsAreListedInOneFailure() {
        home.add("running", runTagged("m1"));
        west.add("stopped", runTagged("m2"));
        AssertionError error = assertThrows(AssertionError.class, () -> run().checkLeftovers());
        assertTrue(error.getMessage().contains("us-east-1") && error.getMessage().contains("us-west-2"), error.getMessage());
    }

    @Test
    void theCheckOfAnyRunFindsWhatAnEarlierRunLeftInEitherRegion() {
        west.add("running", Map.of(Instances.ROLE, "worker", Instances.TEST_RUN, "an-earlier-run"));
        AssertionError error = assertThrows(AssertionError.class,
                () -> Ec2TestRun.checkNoInstanceOfAnyRun(Map.of("us-east-1", home, "us-west-2", west)));
        assertTrue(error.getMessage().contains("us-west-2"), error.getMessage());
    }

    @Test
    void theCheckOfAnyRunPassesWithTerminatedAndForeignInstances() {
        home.add("terminated", Map.of(Instances.TEST_RUN, "an-earlier-run"));
        home.add("running", Map.of(Instances.ROLE, "manager"));   // a manager of the product, not of a test
        assertDoesNotThrow(() -> Ec2TestRun.checkNoInstanceOfAnyRun(Map.of("us-east-1", home, "us-west-2", west)));
    }

    // ---- close: terminate, then the check

    @Test
    void closeTerminatesAndThenChecks() {
        String manager = home.add("running", runTagged("m1"));
        run().close();
        assertEquals("terminated", home.stateOf(manager));
    }

    @Test
    void closeStillChecksWhenTheTerminationFailedAndKeepsBothFailures() {
        String manager = home.add("running", runTagged("m1"));
        west.add("running", runTagged("m2"));
        home.failNext("terminateInstances", new RuntimeException("terminate failed"));
        Ec2TestRun run = run();
        RuntimeException error = assertThrows(RuntimeException.class, run::close);
        assertEquals("terminate failed", error.getMessage());
        assertEquals(1, error.getSuppressed().length);
        assertTrue(error.getSuppressed()[0].getMessage().contains(manager), error.getSuppressed()[0].getMessage());
    }
}
