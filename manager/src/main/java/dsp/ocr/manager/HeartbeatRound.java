package dsp.ocr.manager;

import dsp.ocr.common.Instances;
import dsp.ocr.common.Log;
import java.time.Duration;
import java.util.Optional;

/**
 * One round of the manager's heartbeat thread, every 30 seconds (0002, 0008). It does three things, in this order, and a
 * failure of one does not skip the others:
 *
 * <ol>
 *   <li>Writes the heartbeat (the time of the manager's clock) and the number of clients.</li>
 *   <li>Reads its own instance, and if the client's key {@code dsp-ocr:marked-for-shutdown} is there, asks for the
 *       shutdown. The manager never writes that key.</li>
 *   <li>Asks for the shutdown if it has had no active task for the no-clients time.</li>
 * </ol>
 *
 * After the shutdown has been asked for, only the first step runs: the heartbeat goes on until the manager has terminated
 * its workers, so that they do not judge it dead (0008). The first failure of the round is thrown, after all three steps,
 * to the {@code PeriodicTask}, which logs it and stops the manager only for a failure that will not change (0022).
 */
final class HeartbeatRound implements Runnable {
    private final ManagerTags tags;
    private final Instances instances;
    private final String instanceId;
    private final ManagerStop stop;
    private final IdleTracker idle;
    private final Duration noClientsTime;
    private final Log log;

    HeartbeatRound(ManagerTags tags, Instances instances, String instanceId, ManagerStop stop, IdleTracker idle,
                   Duration noClientsTime, Log log) {
        this.tags = tags;
        this.instances = instances;
        this.instanceId = instanceId;
        this.stop = stop;
        this.idle = idle;
        this.noClientsTime = noClientsTime;
        this.log = log;
    }

    @Override
    public void run() {
        Throwable failure = null;
        try {
            tags.writeHeartbeat();
        } catch (Throwable e) {
            failure = e;
        }
        if (!stop.isShutdownRequested()) {
            try {
                checkTheMark();
            } catch (Throwable e) {
                failure = first(failure, e);
            }
        }
        if (!stop.isShutdownRequested() && idle.idleFor(noClientsTime)) {
            stop.requestShutdown("no clients for " + idle.idleTime().toSeconds() + " seconds (the limit is "
                    + noClientsTime.toSeconds() + ")");
        }
        if (failure instanceof RuntimeException e) {
            throw e;
        }
        if (failure instanceof Error e) {
            throw e;
        }
        if (failure != null) {
            throw new IllegalStateException(failure);
        }
    }

    private void checkTheMark() {
        Optional<Instances.Found> own = instances.byId(instanceId);
        if (own.isEmpty()) {
            log.warn("heartbeat: EC2 does not list the manager's own instance " + instanceId);
            return;
        }
        String client = own.get().tags().get(Instances.MARKED_FOR_SHUTDOWN);
        if (client != null) {
            stop.requestShutdown("the instance is marked for shutdown by client " + client);
        }
    }

    private static Throwable first(Throwable first, Throwable next) {
        if (first == null) {
            return next;
        }
        first.addSuppressed(next);
        return first;
    }
}
