package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ec2.model.DescribeInstancesRequest;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;
import software.amazon.awssdk.services.ec2.model.Filter;
import software.amazon.awssdk.services.ec2.model.Instance;
import software.amazon.awssdk.services.ec2.model.ResourceType;
import software.amazon.awssdk.services.ec2.model.RunInstancesRequest;
import software.amazon.awssdk.services.ec2.model.Tag;
import software.amazon.awssdk.services.ec2.model.TagSpecification;

/** Task 2.2: the fake behaves as the code needs it to, so that the tests that use it mean something. */
class FakeEc2Test {
    private static List<Instance> describe(FakeEc2 ec2, Filter... filters) {
        return ec2.describeInstances(DescribeInstancesRequest.builder().filters(filters).build()).reservations().stream()
                .flatMap(r -> r.instances().stream()).toList();
    }

    private static Filter filter(String name, String... values) {
        return Filter.builder().name(name).values(values).build();
    }

    @Test
    void aLaunchedInstanceIsPendingAndHasTheTagsOfTheRequest() {
        FakeEc2 ec2 = new FakeEc2();
        var response = ec2.runInstances(RunInstancesRequest.builder().minCount(1).maxCount(1).tagSpecifications(
                TagSpecification.builder().resourceType(ResourceType.INSTANCE)
                        .tags(Tag.builder().key("dsp-ocr:role").value("worker").build()).build()).build());
        String id = response.instances().get(0).instanceId();
        assertEquals("pending", ec2.stateOf(id));
        assertEquals(Map.of("dsp-ocr:role", "worker"), ec2.tagsOf(id));
        assertEquals(1, ec2.runRequests.size());
    }

    @Test
    void theLaunchTimeComesFromTheClock() {
        FakeEc2 ec2 = new FakeEc2();
        Instant time = Instant.parse("2026-11-14T12:00:00Z");
        ec2.setClock(Clock.fixed(time, ZoneOffset.UTC));
        String id = ec2.runInstances(RunInstancesRequest.builder().minCount(1).maxCount(1).build()).instances().get(0).instanceId();
        assertEquals(time, describe(ec2).stream().filter(i -> i.instanceId().equals(id)).findFirst().orElseThrow().launchTime());
    }

    @Test
    void describeFiltersByTagKeyTagValueAndState() {
        FakeEc2 ec2 = new FakeEc2();
        String manager = ec2.add("running", Map.of("dsp-ocr:role", "manager"));
        String worker = ec2.add("stopped", Map.of("dsp-ocr:role", "worker", "dsp-ocr:manager-id", "m1"));
        ec2.add("running", Map.of("Name", "somebody else's"));

        assertEquals(2, describe(ec2, filter("tag-key", "dsp-ocr:role")).size());
        assertEquals(List.of(worker), describe(ec2, filter("tag:dsp-ocr:manager-id", "m1")).stream().map(Instance::instanceId).toList());
        assertEquals(List.of(manager), describe(ec2, filter("tag-key", "dsp-ocr:role"), filter("instance-state-name", "running"))
                .stream().map(Instance::instanceId).toList());
        assertEquals(3, describe(ec2).size());
    }

    @Test
    void anUnknownFilterIsAnError() {
        FakeEc2 ec2 = new FakeEc2();
        ec2.add("running", Map.of());
        assertThrows(IllegalArgumentException.class, () -> describe(ec2, filter("availability-zone", "us-east-1a")));
    }

    @Test
    void createTagsAddsAndOverwrites() {
        FakeEc2 ec2 = new FakeEc2();
        String id = ec2.add("running", Map.of("dsp-ocr:status", "starting"));
        ec2.createTags(r -> r.resources(id).tags(Tag.builder().key("dsp-ocr:status").value("active").build(),
                Tag.builder().key("dsp-ocr:clients").value("0").build()));
        assertEquals(Map.of("dsp-ocr:status", "active", "dsp-ocr:clients", "0"), ec2.tagsOf(id));
    }

    @Test
    void terminateEndsTheInstanceAndStopIsRecordedSeparately() {
        FakeEc2 ec2 = new FakeEc2();
        String id = ec2.add("running", Map.of());
        ec2.terminateInstances(r -> r.instanceIds(id));
        assertEquals("terminated", ec2.stateOf(id));
        assertTrue(ec2.stopRequests.isEmpty());
        String other = ec2.add("running", Map.of());
        ec2.stopInstances(r -> r.instanceIds(other));
        assertEquals(1, ec2.stopRequests.size());
    }

    @Test
    void aTerminationThatEc2EndsInTwoStepsPassesThroughShuttingDownAndNeverStopped() {
        FakeEc2 ec2 = new FakeEc2();
        ec2.setTerminationState("shutting-down");
        String id = ec2.add("running", Map.of());
        ec2.terminateInstances(r -> r.instanceIds(id));
        assertEquals("shutting-down", ec2.stateOf(id));
        ec2.setState(id, "terminated");
        assertEquals("terminated", ec2.stateOf(id));
        assertTrue(ec2.stopRequests.isEmpty());
    }

    @Test
    void createTagsOnSeveralInstancesIsOneRequestAndTagsAll() {
        FakeEc2 ec2 = new FakeEc2();
        String a = ec2.add("running", Map.of());
        String b = ec2.add("pending", Map.of());
        String c = ec2.add("running", Map.of());
        ec2.createTags(r -> r.resources(a, b, c).tags(Tag.builder().key("k").value("v").build()));
        assertEquals(1, ec2.tagRequests.size());
        assertEquals("v", ec2.tagsOf(a).get("k"));
        assertEquals("v", ec2.tagsOf(b).get("k"));
        assertEquals("v", ec2.tagsOf(c).get("k"));
    }

    @Test
    void describeByIdGivesOnlyThatInstanceInAnyState() {
        FakeEc2 ec2 = new FakeEc2();
        String id = ec2.add("terminated", Map.of());
        ec2.add("running", Map.of());
        List<Instance> found = ec2.describeInstances(DescribeInstancesRequest.builder().instanceIds(id).build())
                .reservations().stream().flatMap(r -> r.instances().stream()).toList();
        assertEquals(1, found.size());
        assertEquals(id, found.get(0).instanceId());
    }

    @Test
    void failNextThrowsOnceAndFailAfterSkipsCalls() {
        FakeEc2 ec2 = new FakeEc2();
        ec2.failNext("runInstances", Ec2Exception.builder().message("boom").build());
        assertThrows(Ec2Exception.class, () -> ec2.runInstances(RunInstancesRequest.builder().minCount(1).maxCount(1).build()));
        ec2.runInstances(RunInstancesRequest.builder().minCount(1).maxCount(1).build());
        assertEquals(1, ec2.instanceCount());

        ec2.failAfter("describeInstances", 1, Ec2Exception.builder().message("later").build());
        describe(ec2);
        assertThrows(Ec2Exception.class, () -> describe(ec2));
        describe(ec2);
    }

    @Test
    void anUnknownInstanceIsAnError() {
        FakeEc2 ec2 = new FakeEc2();
        assertThrows(Ec2Exception.class, () -> ec2.createTags(r -> r.resources("i-nothing")
                .tags(Tag.builder().key("k").value("v").build())));
    }
}
