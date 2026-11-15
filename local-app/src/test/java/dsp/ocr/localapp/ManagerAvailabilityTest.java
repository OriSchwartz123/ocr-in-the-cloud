package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.Instances;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Task 3.1 (0002, "The client's check of the heartbeat", "A manager that is starting"): a pure function and a test clock. */
class ManagerAvailabilityTest {
    private static final Instant NOW = Instant.parse("2026-11-14T12:00:00Z");

    private static Instances.Found manager(String state, String status, Duration heartbeatAge, String clients, String capacity) {
        Map<String, String> tags = new HashMap<>();
        tags.put(Instances.ROLE, "manager");
        if (status != null) {
            tags.put(Instances.STATUS, status);
        }
        if (heartbeatAge != null) {
            tags.put(Instances.HEARTBEAT, NOW.minus(heartbeatAge).toString());
        }
        if (clients != null) {
            tags.put(Instances.CLIENTS, clients);
        }
        if (capacity != null) {
            tags.put(Instances.CAPACITY, capacity);
        }
        return new Instances.Found("i-1", state, tags, NOW.minusSeconds(600));
    }

    private static boolean available(Instances.Found manager) {
        return ManagerAvailability.available(manager, NOW);
    }

    @Test
    void anActiveManagerWithARecentHeartbeatAndFreeCapacityIsAvailable() {
        assertTrue(available(manager("running", "active", Duration.ofSeconds(40), "1", "2")));
    }

    @Test
    void anActiveManagerWhoseHeartbeatIs120SecondsOldIsNotAvailable() {
        assertFalse(available(manager("running", "active", Duration.ofSeconds(120), "1", "2")));
    }

    @Test
    void theLimitOfAnActiveManagerIs90Seconds() {
        assertTrue(available(manager("running", "active", Duration.ofSeconds(90), "0", "2")));
        assertFalse(available(manager("running", "active", Duration.ofSeconds(91), "0", "2")));
    }

    @Test
    void aStartingManagerHasThreeMinutesOfGrace() {
        assertTrue(available(manager("pending", "starting", Duration.ofSeconds(120), "1", "2")));
        assertTrue(available(manager("running", "starting", Duration.ofSeconds(180), "1", "2")));
        assertFalse(available(manager("running", "starting", Duration.ofMinutes(4), "1", "2")));
    }

    @Test
    void aHeartbeatAheadOfTheClockIsLive() {
        assertTrue(available(manager("running", "active", Duration.ofSeconds(-10), "0", "2")));
        assertTrue(available(manager("running", "starting", Duration.ofSeconds(-10), "1", "2")));
    }

    @Test
    void aFullManagerIsNotAvailable() {
        assertFalse(available(manager("running", "active", Duration.ofSeconds(10), "2", "2")));
        assertFalse(available(manager("running", "active", Duration.ofSeconds(10), "3", "2")));
    }

    /** The launching client writes clients=1 and the capacity: with a capacity of 1 a second client must not join (0002). */
    @Test
    void aStartingManagerWithCapacity1AndOneClientIsFull() {
        assertFalse(available(manager("pending", "starting", Duration.ofSeconds(5), "1", "1")));
        assertTrue(available(manager("pending", "starting", Duration.ofSeconds(5), "1", "2")));
    }

    @Test
    void aManagerThatIsShuttingDownIsNotAvailable() {
        assertFalse(available(manager("running", "shutting-down", Duration.ofSeconds(10), "0", "2")));
    }

    @Test
    void onlyAPendingOrRunningInstanceIsAvailable() {
        for (String state : new String[] {"shutting-down", "stopping", "stopped", "terminated"}) {
            assertFalse(available(manager(state, "active", Duration.ofSeconds(10), "0", "2")), state);
        }
        assertTrue(available(manager("pending", "active", Duration.ofSeconds(10), "0", "2")));
    }

    @Test
    void aManagerWithAMissingOrBrokenTagIsNotAvailable() {
        assertFalse(available(manager("running", null, Duration.ofSeconds(10), "0", "2")));
        assertFalse(available(manager("running", "active", null, "0", "2")));
        assertFalse(available(manager("running", "active", Duration.ofSeconds(10), null, "2")));
        assertFalse(available(manager("running", "active", Duration.ofSeconds(10), "0", null)));
        assertFalse(available(manager("running", "active", Duration.ofSeconds(10), "many", "2")));
        assertFalse(available(manager("running", "mystery", Duration.ofSeconds(10), "0", "2")));
        Instances.Found brokenTime = new Instances.Found("i-1", "running", Map.of(Instances.ROLE, "manager",
                Instances.STATUS, "active", Instances.HEARTBEAT, "yesterday", Instances.CLIENTS, "0", Instances.CAPACITY, "2"), NOW);
        assertFalse(available(brokenTime));
    }

    // ---- scaling-and-lifecycle 5.1 (0002, "A live manager, and a manager marked for shutdown")

    private static Instances.Found marked(Instances.Found manager) {
        Map<String, String> tags = new HashMap<>(manager.tags());
        tags.put(Instances.MARKED_FOR_SHUTDOWN, "11111111-1111-1111-1111-111111111111");
        return new Instances.Found(manager.id(), manager.state(), tags, manager.launchTime());
    }

    @Test
    void aFullManagerIsLiveButNotAvailable() {
        Instances.Found full = manager("running", "active", Duration.ofSeconds(10), "2", "2");
        assertTrue(ManagerAvailability.live(full, NOW));
        assertFalse(available(full));
    }

    @Test
    void liveFollowsTheRulesOfStateStatusAndHeartbeatWhateverTheCapacity() {
        assertTrue(ManagerAvailability.live(manager("running", "active", Duration.ofSeconds(90), "5", "2"), NOW));
        assertFalse(ManagerAvailability.live(manager("running", "active", Duration.ofSeconds(91), "0", "2"), NOW));
        assertTrue(ManagerAvailability.live(manager("pending", "starting", Duration.ofSeconds(180), "1", "1"), NOW));
        assertFalse(ManagerAvailability.live(manager("running", "starting", Duration.ofMinutes(4), "0", "2"), NOW));
        assertFalse(ManagerAvailability.live(manager("running", "shutting-down", Duration.ofSeconds(10), "0", "2"), NOW));
        assertFalse(ManagerAvailability.live(manager("stopped", "active", Duration.ofSeconds(10), "0", "2"), NOW));
        assertTrue(ManagerAvailability.live(manager("running", "active", Duration.ofSeconds(-10), "0", "2"), NOW));
    }

    @Test
    void liveDoesNotNeedTheClientsAndCapacityTagsAvailableDoes() {
        Instances.Found noCounts = manager("running", "active", Duration.ofSeconds(10), null, null);
        assertTrue(ManagerAvailability.live(noCounts, NOW));
        assertFalse(available(noCounts));
    }

    @Test
    void aMarkedManagerIsNeitherLiveNorAvailableWhateverItsHeartbeat() {
        Instances.Found marked = marked(manager("running", "active", Duration.ofSeconds(5), "0", "2"));
        assertFalse(ManagerAvailability.live(marked, NOW));
        assertFalse(available(marked));
        assertFalse(ManagerAvailability.live(marked(manager("pending", "starting", Duration.ofSeconds(5), "1", "2")), NOW));
    }

    @Test
    void theLimitsAreTheOnesOf0002() {
        assertEquals(Duration.ofSeconds(90), ManagerAvailability.LIVE_ACTIVE);
        assertEquals(Duration.ofMinutes(3), ManagerAvailability.LIVE_STARTING);
    }
}
