package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeEc2;
import dsp.ocr.common.Instances;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;

/** Tasks 4.3 and 4.4 (0002, 0008): what the manager writes on its own instance, and only that. */
class ManagerTagsTest {
    private static final UUID MANAGER = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final Instant T0 = Instant.parse("2026-11-14T12:00:00Z");

    private final FakeEc2 ec2 = new FakeEc2();
    private final AtomicInteger clients = new AtomicInteger();
    private final String instance = ec2.add("running", Map.of(Instances.ROLE, "manager", Instances.STATUS, "starting",
            Instances.HEARTBEAT, T0.minusSeconds(5).toString(), Instances.CAPACITY, "2", Instances.CLIENTS, "1",
            Instances.TEST_RUN, "run-1"));
    private Instant now = T0;

    private ManagerTags tags() {
        return new ManagerTags(new Instances(ec2), instance, MANAGER, 2, () -> now, clients::get);
    }

    @Test
    void theStartupOverwritesWhatTheLaunchingClientSet() {
        tags().writeStartup();
        Map<String, String> written = ec2.tagsOf(instance);
        assertEquals(MANAGER.toString(), written.get(Instances.MANAGER_ID));
        assertEquals("0", written.get(Instances.CLIENTS));
        assertEquals("2", written.get(Instances.CAPACITY));
        assertEquals("active", written.get(Instances.STATUS));
        assertEquals(T0.toString(), written.get(Instances.HEARTBEAT));
    }

    @Test
    void theStatusShuttingDownIsOneKeyOnlyAndTheHeartbeatNeverOverwritesIt() {
        ManagerTags tags = tags();
        tags.writeStartup();
        tags.writeStatus("shutting-down");
        assertEquals("shutting-down", ec2.tagsOf(instance).get(Instances.STATUS));
        assertEquals(Map.of(Instances.STATUS, "shutting-down"),
                ec2.tagRequests.get(ec2.tagRequests.size() - 1).tags().stream()
                        .collect(java.util.stream.Collectors.toMap(t -> t.key(), t -> t.value())));
        now = T0.plusSeconds(30);
        clients.set(1);
        tags.writeHeartbeat();
        assertEquals("shutting-down", ec2.tagsOf(instance).get(Instances.STATUS));
        assertEquals(T0.plusSeconds(30).toString(), ec2.tagsOf(instance).get(Instances.HEARTBEAT));
    }

    @Test
    void aFailedWriteOfTheStatusIsThrown() {
        ec2.failNext("createTags", Ec2Exception.builder().message("server error").build());
        assertThrows(Ec2Exception.class, () -> tags().writeStatus("shutting-down"));
    }
    @Test
    void theStartupIsOneCall() {
        tags().writeStartup();
        assertEquals(1, ec2.tagRequests.size());
    }

    @Test
    void theStartupLeavesTheKeysOfOthersAlone() {
        tags().writeStartup();
        Map<String, String> written = ec2.tagsOf(instance);
        assertEquals("manager", written.get(Instances.ROLE));
        assertEquals("run-1", written.get(Instances.TEST_RUN));
    }

    @Test
    void onlyTheFiveOwnKeysAreWrittenAndNeverTheMarkedForShutdownKey() {
        ManagerTags tags = tags();
        tags.writeStartup();
        tags.writeHeartbeat();
        for (var request : ec2.tagRequests) {
            request.tags().forEach(tag -> assertTrue(
                    java.util.Set.of(Instances.MANAGER_ID, Instances.CLIENTS, Instances.CAPACITY, Instances.STATUS,
                            Instances.HEARTBEAT).contains(tag.key()), tag.key()));
            request.tags().forEach(tag -> assertFalse(tag.key().contains("shutdown"), tag.key()));
        }
    }

    @Test
    void theHeartbeatWritesTheClockTimeAndTheCurrentNumberOfClientsInOneCall() {
        ManagerTags tags = tags();
        tags.writeStartup();
        now = T0.plusSeconds(30);
        clients.set(2);
        tags.writeHeartbeat();
        assertEquals(2, ec2.tagRequests.size());
        Map<String, String> written = ec2.tagsOf(instance);
        assertEquals(T0.plusSeconds(30).toString(), written.get(Instances.HEARTBEAT));
        assertEquals("2", written.get(Instances.CLIENTS));
        assertEquals("active", written.get(Instances.STATUS));
    }

    @Test
    void theHeartbeatValueChangesBetweenRounds() {
        ManagerTags tags = tags();
        tags.writeHeartbeat();
        String first = ec2.tagsOf(instance).get(Instances.HEARTBEAT);
        now = now.plusSeconds(30);
        tags.writeHeartbeat();
        assertFalse(first.equals(ec2.tagsOf(instance).get(Instances.HEARTBEAT)));
    }

    @Test
    void aFailedWriteThrowsToTheCaller() {
        ec2.failNext("createTags", Ec2Exception.builder().message("RequestLimitExceeded").build());
        assertThrows(Ec2Exception.class, () -> tags().writeHeartbeat());
    }

    @Test
    void theClockIsReadAtEveryWrite() {
        Clock clock = Clock.fixed(T0, ZoneOffset.UTC);
        new ManagerTags(new Instances(ec2), instance, MANAGER, 2, clock::instant, clients::get).writeHeartbeat();
        assertEquals(T0.toString(), ec2.tagsOf(instance).get(Instances.HEARTBEAT));
    }
}
