package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;

/** Task 2.3 (design D1): what the system counts as its instances, and the tags read back. */
class InstancesTest {
    private static Set<String> ids(List<Instances.Found> found) {
        return found.stream().map(Instances.Found::id).collect(Collectors.toSet());
    }

    @Test
    void theSystemIsEveryInstanceWithTheRoleTagInEveryStateButTerminated() {
        FakeEc2 ec2 = new FakeEc2();
        Instances instances = new Instances(ec2);
        String pending = ec2.add("pending", Map.of(Instances.ROLE, "manager"));
        String running = ec2.add("running", Map.of(Instances.ROLE, "worker"));
        String shuttingDown = ec2.add("shutting-down", Map.of(Instances.ROLE, "worker"));
        String stopping = ec2.add("stopping", Map.of(Instances.ROLE, "worker"));
        String stopped = ec2.add("stopped", Map.of(Instances.ROLE, "worker"));
        ec2.add("terminated", Map.of(Instances.ROLE, "worker"));
        assertEquals(Set.of(pending, running, shuttingDown, stopping, stopped), ids(instances.system()));
    }

    @Test
    void anInstanceWithoutTheRoleTagIsNotTheSystems() {
        FakeEc2 ec2 = new FakeEc2();
        ec2.add("running", Map.of("Name", "another project"));
        assertEquals(0, new Instances(ec2).system().size());
    }

    @Test
    void workersOfOneManagerAreFoundByItsManagerId() {
        FakeEc2 ec2 = new FakeEc2();
        Instances instances = new Instances(ec2);
        String mine = ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m1"));
        String stoppedOfMine = ec2.add("stopped", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m1"));
        ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m2"));
        ec2.add("running", Map.of(Instances.ROLE, "manager", Instances.MANAGER_ID, "m1"));
        ec2.add("terminated", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m1"));
        assertEquals(Set.of(mine, stoppedOfMine), ids(instances.workersOf("m1")));
    }

    @Test
    void managersAreTheOnesWithTheManagerRole() {
        FakeEc2 ec2 = new FakeEc2();
        String manager = ec2.add("running", Map.of(Instances.ROLE, "manager"));
        ec2.add("running", Map.of(Instances.ROLE, "worker"));
        ec2.add("terminated", Map.of(Instances.ROLE, "manager"));
        assertEquals(Set.of(manager), ids(new Instances(ec2).managers()));
    }

    @Test
    void notTerminatedCountsEveryInstanceOfTheRegionWhateverItsTags() {
        FakeEc2 ec2 = new FakeEc2();
        ec2.add("running", Map.of("Name", "another project"));
        ec2.add("stopped", Map.of());
        ec2.add("terminated", Map.of());
        assertEquals(2, new Instances(ec2).notTerminated().size());
    }

    @Test
    void theTagsAreReadBack() {
        FakeEc2 ec2 = new FakeEc2();
        String id = ec2.add("running", Map.of(Instances.ROLE, "manager", Instances.CLIENTS, "1"));
        Instances.Found found = new Instances(ec2).system().get(0);
        assertEquals(id, found.id());
        assertEquals("running", found.state());
        assertEquals("manager", found.tags().get(Instances.ROLE));
        assertEquals("1", found.tags().get(Instances.CLIENTS));
    }

    @Test
    void tagWritesOneCallWithEveryTag() {
        FakeEc2 ec2 = new FakeEc2();
        String id = ec2.add("running", Map.of(Instances.STATUS, "starting"));
        new Instances(ec2).tag(id, Map.of(Instances.STATUS, "active", Instances.CLIENTS, "0"));
        assertEquals(1, ec2.tagRequests.size());
        assertEquals(Map.of(Instances.STATUS, "active", Instances.CLIENTS, "0"), ec2.tagsOf(id));
    }

    @Test
    void theLaunchTimeOfOneInstanceIsRead() {
        FakeEc2 ec2 = new FakeEc2();
        Instant time = Instant.parse("2026-11-14T12:00:00Z");
        ec2.setClock(Clock.fixed(time, ZoneOffset.UTC));
        String id = ec2.add("running", Map.of());
        assertEquals(time, new Instances(ec2).launchTime(id));
    }

    @Test
    void byIdGivesTheInstanceInEveryStateEvenTerminated() {
        FakeEc2 ec2 = new FakeEc2();
        String id = ec2.add("terminated", Map.of(Instances.ROLE, "manager", Instances.HEARTBEAT, "t1"));
        Instances.Found found = new Instances(ec2).byId(id).orElseThrow();
        assertEquals(id, found.id());
        assertEquals("terminated", found.state());
        assertEquals("t1", found.tags().get(Instances.HEARTBEAT));
        assertEquals(1, ec2.describeRequests.size());
        assertEquals(List.of(id), ec2.describeRequests.get(0).instanceIds());
    }

    @Test
    void byIdOfAnInstanceThatEc2NoLongerListsIsEmpty() {
        FakeEc2 ec2 = new FakeEc2();
        assertTrue(new Instances(ec2).byId("i-0123456789abcdef0").isEmpty());
    }

    @Test
    void byIdOfAnInstanceThatEc2ReportsAsNotFoundIsEmpty() {
        FakeEc2 ec2 = new FakeEc2();
        ec2.failNext("describeInstances", notFound());
        assertTrue(new Instances(ec2).byId("i-0123456789abcdef0").isEmpty());
    }

    @Test
    void byIdThrowsAnyOtherFailure() {
        FakeEc2 ec2 = new FakeEc2();
        ec2.failNext("describeInstances", Ec2Exception.builder().message("server error").build());
        assertThrows(Ec2Exception.class, () -> new Instances(ec2).byId("i-0123456789abcdef0"));
    }

    private static Ec2Exception notFound() {
        return (Ec2Exception) Ec2Exception.builder().message("The instance ID does not exist")
                .awsErrorDetails(AwsErrorDetails.builder().errorCode("InvalidInstanceID.NotFound").build()).build();
    }

    @Test
    void oneCreateTagsRequestTagsSeveralInstances() {
        FakeEc2 ec2 = new FakeEc2();
        String a = ec2.add("running", Map.of(Instances.ROLE, "manager"));
        String b = ec2.add("pending", Map.of(Instances.ROLE, "manager"));
        String c = ec2.add("running", Map.of(Instances.ROLE, "manager"));
        new Instances(ec2).tag(List.of(a, b, c), Map.of(Instances.MARKED_FOR_SHUTDOWN, "client-1"));
        assertEquals(1, ec2.tagRequests.size());
        assertEquals(List.of(a, b, c), ec2.tagRequests.get(0).resources());
        for (String id : List.of(a, b, c)) {
            assertEquals("client-1", ec2.tagsOf(id).get(Instances.MARKED_FOR_SHUTDOWN));
        }
    }

    @Test
    void theMarkedForShutdownKeyIsInTheSystemsPrefix() {
        assertEquals("dsp-ocr:marked-for-shutdown", Instances.MARKED_FOR_SHUTDOWN);
    }

    @Test
    void terminateCallsTerminateAndNeverStop() {
        FakeEc2 ec2 = new FakeEc2();
        String id = ec2.add("running", Map.of());
        new Instances(ec2).terminate(List.of(id));
        assertEquals("terminated", ec2.stateOf(id));
        assertTrue(ec2.stopRequests.isEmpty());
    }

    @Test
    void terminateOfNoInstanceMakesNoCall() {
        FakeEc2 ec2 = new FakeEc2();
        new Instances(ec2).terminate(List.of());
        assertTrue(ec2.terminateRequests.isEmpty());
    }
}
