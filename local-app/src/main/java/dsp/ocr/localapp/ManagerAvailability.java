package dsp.ocr.localapp;

import dsp.ocr.common.Instances;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * Whether one manager is live, and whether it is available to a client (0002, "A live manager, and a manager marked for
 * shutdown"). A manager is <em>live</em> when its instance is {@code pending} or {@code running}, its status is {@code active}
 * or {@code starting}, its heartbeat is live, and the client's key {@code dsp-ocr:marked-for-shutdown} is not on it (0008). It
 * is <em>available</em> when it is live and has free capacity. The client's safety net asks for live (capacity does not
 * matter: a full manager frees up in the end), the choice of a manager at startup asks for available. A pure function of its
 * tags and the client's clock, read once: the client does not wait to see the value change ("The client's check of the heartbeat").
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
        if (!live(manager, now)) {
            return false;
        }
        Integer clients = parseInt(manager.tags().get(Instances.CLIENTS));
        Integer capacity = parseInt(manager.tags().get(Instances.CAPACITY));
        return clients != null && capacity != null && clients < capacity;
    }

    static boolean live(Instances.Found manager, Instant now) {
        if (manager.tags().containsKey(Instances.MARKED_FOR_SHUTDOWN)) {
            return false;   // the client that sent terminate marked it: it is about to stop receiving (0008)
        }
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
        return heartbeat != null && !heartbeat.isBefore(now.minus(window));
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
