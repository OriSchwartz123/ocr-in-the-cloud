package dsp.ocr.manager;

import dsp.ocr.common.Instances;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * What the manager writes on its own instance (0002): its manager ID, its current number of clients, its capacity
 * (manager-clients-n), its status, and the heartbeat time of its own clock. At startup it overwrites what the launching client
 * set while the manager was still booting (status {@code starting}, 1 client). Only these five keys: the manager never writes the
 * "marked for shutdown" key, which belongs to the client (0008).
 */
final class ManagerTags {
    private final Instances instances;
    private final String instanceId;
    private final UUID managerId;
    private final int capacity;
    private final Supplier<Instant> clock;
    private final IntSupplier clients;

    ManagerTags(Instances instances, String instanceId, UUID managerId, int capacity, Supplier<Instant> clock,
                IntSupplier clients) {
        this.instances = instances;
        this.instanceId = instanceId;
        this.managerId = managerId;
        this.capacity = capacity;
        this.clock = clock;
        this.clients = clients;
    }

    /** The first write: the manager is up, with its queues created, and has no client yet. */
    void writeStartup() {
        instances.tag(instanceId, Map.of(
                Instances.MANAGER_ID, managerId.toString(),
                Instances.CLIENTS, "0",
                Instances.CAPACITY, Integer.toString(capacity),
                Instances.STATUS, "active",
                Instances.HEARTBEAT, clock.get().toString()));
    }

    /** The one key that the shutdown writes, as the first step of its procedure (0002, 0008). */
    void writeStatus(String status) {
        instances.tag(instanceId, Map.of(Instances.STATUS, status));
    }

    /**
     * Every heartbeat round, and whenever the number of clients changes: the time of the manager's clock, which only
     * changes between rounds, and the current number of clients, in one call.
     */
    void writeHeartbeat() {
        instances.tag(instanceId, Map.of(
                Instances.HEARTBEAT, clock.get().toString(),
                Instances.CLIENTS, Integer.toString(clients.getAsInt())));
    }
}
