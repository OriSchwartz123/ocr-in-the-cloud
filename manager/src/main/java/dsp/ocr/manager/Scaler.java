package dsp.ocr.manager;

import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.Log;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Settings;
import dsp.ocr.common.UserData;
import java.util.Map;
import java.util.UUID;

/**
 * One round of the manager's scaling up (ec2-deployment, design D8; 0003): m = ceil(messages in its worker queue / n),
 * waiting and in-flight together; target = min(m, the per-manager worker cap, k + the free places under the global
 * instance cap); and target − k launches when that is positive. k counts this manager's workers in every state but
 * {@code terminated}, found by its manager ID, so a stopped worker still holds its place.
 *
 * <p>It never scales down; that is {@code scaling-and-lifecycle}. It runs on the one thread of a {@link PeriodicTask}, so no
 * two rounds overlap. A failure of a call reaches that task, which logs it and tries again at the next round (0003).
 */
final class Scaler implements Runnable {
    private final Queues queues;
    private final String workerQueueUrl;
    private final String resultsQueueUrl;
    private final Instances instances;
    private final Launcher launcher;
    private final Settings settings;
    private final UUID managerId;
    private final int workerFilesN;
    private final Log log;

    Scaler(Queues queues, String workerQueueUrl, String resultsQueueUrl, Instances instances, Launcher launcher,
           Settings settings, UUID managerId, int workerFilesN, Log log) {
        this.queues = queues;
        this.workerQueueUrl = workerQueueUrl;
        this.resultsQueueUrl = resultsQueueUrl;
        this.instances = instances;
        this.launcher = launcher;
        this.settings = settings;
        this.managerId = managerId;
        this.workerFilesN = workerFilesN;
        this.log = log;
    }

    @Override
    public void run() {
        int messages = queues.messageCount(workerQueueUrl);
        int m = (messages + workerFilesN - 1) / workerFilesN;
        int k = instances.workersOf(managerId.toString()).size();
        int free = Math.max(0, settings.instancesGlobalCap() - instances.system().size());
        int target = Math.min(m, Math.min(settings.perManagerWorkerCap(), k + free));
        if (target <= k) {
            return;
        }
        log.info("scaling: " + messages + " message(s), m=" + m + ", k=" + k + ", free places=" + free + ", target=" + target
                + ": launching " + (target - k) + " worker(s)");
        String script = UserData.forWorker(settings, workerQueueUrl, resultsQueueUrl, false);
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
}
