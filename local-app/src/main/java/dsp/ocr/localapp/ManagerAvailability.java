package dsp.ocr.localapp;

import dsp.ocr.common.Instances;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * Whether one manager is available to a client (0002): its instance is {@code pending} or {@code running}, its status is
 * {@code active} or {@code starting}, its heartbeat is live, and it has free capacity. A pure function of its tags and the
 * client's clock, read once: the client does not wait to see the value change ("The client's check of the heartbeat").
 *
 * <p>A heartbeat is live when its time is within the last 90 seconds of the client's clock, within the last 3 minutes
 * for a manager that is still starting, or ahead of the clock. A {@code pending} instance counts, because a manager that
 * the client launched is {@code pending} for its first seconds, and that is exactly the case of {@code starting}.
 */
final class ManagerAvailability {
    /** Three heartbeat intervals of 30 seconds (0002). */
    static final Duration LIVE_ACTIVE = Duration.ofSeconds(90);
    /** A manager that is still booting has longer: the instance boots, downloads its JAR and starts Java (0002). */
    static final Duration LIVE_STARTING = Duration.ofMinutes(3);

    private ManagerAvailability() {
    }

    static boolean available(Instances.Found manager, Instant now) {
        if (!manager.state().equals("pending") && !manager.state().equals("running")) {
            return false;
        }
        String status = manager.tags().get(Instances.STATUS);
        Duration window;
        if ("active".equals(status)) {
            window = LIVE_ACTIVE;
        } else if ("starting".equals(status)) {
            window = LIVE_STARTING;
        } else {
            return false;   // shutting-down, no status, or a value that this version does not know
        }
        Instant heartbeat = parseTime(manager.tags().get(Instances.HEARTBEAT));
        if (heartbeat == null || heartbeat.isBefore(now.minus(window))) {
            return false;
        }
        Integer clients = parseInt(manager.tags().get(Instances.CLIENTS));
        Integer capacity = parseInt(manager.tags().get(Instances.CAPACITY));
        return clients != null && capacity != null && clients < capacity;
    }

    private static Instant parseTime(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static Integer parseInt(String value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
