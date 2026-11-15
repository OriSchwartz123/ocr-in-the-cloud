package dsp.ocr.worker;

import dsp.ocr.common.Instances;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * One round of the worker's watch on its manager (0002, 0008): it reads the manager's instance by its ID and decides whether
 * the manager is dead. It runs on the one thread of a {@code PeriodicTask}, every 30 seconds, so it keeps its state with no
 * lock.
 *
 * <ul>
 *   <li>An instance that EC2 no longer lists, or that is {@code shutting-down}, {@code terminated}, {@code stopping} or
 *       {@code stopped}, is dead at that read: it will never write a heartbeat again.</li>
 *   <li>Otherwise the heartbeat value is compared with the value of the last read, never with this computer's clock (0002).
 *       The first read only sets the value; each later read with no change is a miss; a change resets the misses; the third
 *       miss makes the manager dead.</li>
 *   <li>A read that fails throws, so it counts nothing: otherwise an EC2 outage of about 90 seconds would make every worker
 *       delete a live manager's queues (0008). The {@code PeriodicTask} logs it and runs the next round.</li>
 *   <li>The manager's status tag {@code shutting-down} is not dead: its heartbeat goes on until its workers are terminated.</li>
 * </ul>
 *
 * The death is reported once, to {@code onDead}, with a reason for the log.
 */
final class ManagerWatch implements Runnable {
    /** The number of reads in a row with no change that make a manager dead (0002). */
    static final int MISSES_TO_DEAD = 3;

    private static final List<String> ENDED_STATES = List.of("shutting-down", "terminated", "stopping", "stopped");

    private final Instances instances;
    private final String managerInstance;
    private final Consumer<String> onDead;
    private boolean reported;
    private boolean valueKnown;
    private String lastValue;
    private int misses;

    ManagerWatch(Instances instances, String managerInstance, Consumer<String> onDead) {
        this.instances = instances;
        this.managerInstance = managerInstance;
        this.onDead = onDead;
    }

    @Override
    public void run() {
        if (reported) {
            return;
        }
        Optional<Instances.Found> found = instances.byId(managerInstance);
        if (found.isEmpty()) {
            dead("its instance " + managerInstance + " is not listed by EC2");
            return;
        }
        Instances.Found manager = found.get();
        if (ENDED_STATES.contains(manager.state())) {
            dead("its instance " + managerInstance + " is " + manager.state());
            return;
        }
        String value = manager.tags().get(Instances.HEARTBEAT);
        if (!valueKnown) {
            valueKnown = true;
            lastValue = value;
            return;
        }
        if (java.util.Objects.equals(value, lastValue)) {
            misses++;
            if (misses >= MISSES_TO_DEAD) {
                dead("the heartbeat of " + managerInstance + " did not change in " + misses + " reads in a row (" + lastValue + ")");
            }
        } else {
            misses = 0;
            lastValue = value;
        }
    }

    private void dead(String reason) {
        reported = true;
        onDead.accept(reason);
    }
}
