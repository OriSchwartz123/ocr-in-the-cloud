package dsp.ocr.manager;

import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.Log;
import dsp.ocr.common.PeriodicTask;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Settings;
import dsp.ocr.common.UserData;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One round of the manager's scaling (design D5 of scaling-and-lifecycle; 0003): m = ceil(messages in its worker queue / n),
 * waiting and in-flight together; target = min(m, the per-manager worker cap, k + the free places under the global
 * instance cap); and target − k launches when that is positive. k counts this manager's workers in every state but
 * {@code terminated}, found by its manager ID, so a stopped worker still holds its place, and a worker that is
 * {@code shutting-down} still holds its slot against the global instance cap.
 *
 * <p>Scale-down with hysteresis ("Scale-down" in 0003): a round that does not launch is <em>over</em> when k' − target is
 * greater than the margin of {@value #MARGIN} worker, where k' is k without the workers that are {@code shutting-down}
 * (they are already ending, so counting them would shut a second worker down for nothing). After
 * {@value #ROUNDS_TO_SHUT_DOWN} consecutive rounds that are over, the round terminates one worker (never stops it): a
 * {@code stopped} one if there is one, otherwise the one launched last, and the count starts again. A round that is not over
 * resets the count, and so does a round that launches. The count is a field that only the one thread of the
 * {@link PeriodicTask} touches, so it needs no lock, and no two rounds overlap.
 *
 * <p>A failure of a call reaches that task, which logs it and tries again at the next round (0003).
 */
final class Scaler implements Runnable {
    /** The number of workers that the manager keeps above its target (0003, "Scale-down"). */
    static final int MARGIN = 1;
    /** The consecutive rounds that are over before one worker is shut down: about 90 seconds at 30 seconds a round. */
    static final int ROUNDS_TO_SHUT_DOWN = 3;

    private final Queues queues;
    private final String workerQueueUrl;
    private final String resultsQueueUrl;
    private final Instances instances;
    private final Launcher launcher;
    private final Settings settings;
    private final UUID managerId;
    private final String instanceId;
    private final int workerFilesN;
    private final Log log;
    private int roundsOver;

    Scaler(Queues queues, String workerQueueUrl, String resultsQueueUrl, Instances instances, Launcher launcher,
           Settings settings, UUID managerId, String instanceId, int workerFilesN, Log log) {
        this.queues = queues;
        this.workerQueueUrl = workerQueueUrl;
        this.resultsQueueUrl = resultsQueueUrl;
        this.instances = instances;
        this.launcher = launcher;
        this.settings = settings;
        this.managerId = managerId;
        this.instanceId = instanceId;
        this.workerFilesN = workerFilesN;
        this.log = log;
    }

    @Override
    public void run() {
        int messages = queues.messageCount(workerQueueUrl);
        int m = (messages + workerFilesN - 1) / workerFilesN;
        List<Instances.Found> workers = instances.workersOf(managerId.toString());
        int k = workers.size();
        int free = Math.max(0, settings.instancesGlobalCap() - instances.system().size());
        int target = Math.min(m, Math.min(settings.perManagerWorkerCap(), k + free));
        if (target <= k) {
            scaleDown(workers, target);
            return;
        }
        roundsOver = 0;
        log.info("scaling: " + messages + " message(s), m=" + m + ", k=" + k + ", free places=" + free + ", target=" + target
                + ": launching " + (target - k) + " worker(s)");
        String script = UserData.forWorker(settings, workerQueueUrl, resultsQueueUrl, instanceId, false);
        Map<String, String> tags = Map.of(
                Instances.ROLE, Instances.ROLE_WORKER,
                Instances.MANAGER_ID, managerId.toString(),
                Instances.NAME, "dsp-ocr worker");
        for (int launched = k; launched < target; launched++) {
            try {
                String id = launcher.launch(settings.workerInstanceType(), Launcher.CreditMode.UNLIMITED, tags, script);
                log.info("scaling: launched the worker " + id);
            } catch (Launcher.CapReachedException full) {
                // Another component took the free places since the count above; the next round counts again.
                log.info("scaling: the global instance cap is reached (" + full.count() + " of " + full.cap()
                        + "): " + (target - launched) + " worker(s) not launched in this round");
                return;
            }
        }
    }

    /** The round did not launch: counts it if it is over, and shuts one worker down after the third in a row. */
    private void scaleDown(List<Instances.Found> workers, int target) {
        List<Instances.Found> ending = workers.stream().filter(w -> !w.state().equals("shutting-down")).toList();
        if (ending.size() - target <= MARGIN) {
            roundsOver = 0;
            return;
        }
        roundsOver++;
        if (roundsOver < ROUNDS_TO_SHUT_DOWN) {
            return;
        }
        roundsOver = 0; // before the call, so that a failed call starts the count again
        Instances.Found chosen = ending.stream().filter(w -> w.state().equals("stopped")).findFirst()
                .orElseGet(() -> ending.stream().max(Comparator.comparing(Instances.Found::launchTime)).orElseThrow());
        log.info("scaling: " + ROUNDS_TO_SHUT_DOWN + " rounds in a row with " + ending.size() + " workers and a target of "
                + target + ": shutting down the worker " + chosen.id() + " (" + chosen.state() + ")");
        instances.terminate(List.of(chosen.id()));
    }
}
