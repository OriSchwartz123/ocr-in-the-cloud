package dsp.ocr.manager;

import dsp.ocr.common.Log;
import dsp.ocr.common.OcrResult;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Received;
import java.time.Duration;
import java.util.Optional;

/**
 * The results thread (design D3, D7, 0022): it receives OCR results from the manager's results queue and hands each to
 * the pool, to the actor of its task ID, where it is recorded in sequence with the rest of the work of that task.
 */
final class ResultsLoop implements Runnable {
    /** The wait after a failed receive (0021, 0022): one long-polling period. */
    static final Duration PAUSE_AFTER_FAILED_RECEIVE = Duration.ofSeconds(20);

    private final Queues queues;
    private final String resultsQueueUrl;
    private final TaskActors actors;
    private final TaskJobs jobs;
    private final ManagerStop stop;
    private final Sleeper sleeper;
    private final Log log;

    ResultsLoop(Queues queues, String resultsQueueUrl, TaskActors actors, TaskJobs jobs, ManagerStop stop, Sleeper sleeper,
                Log log) {
        this.queues = queues;
        this.resultsQueueUrl = resultsQueueUrl;
        this.actors = actors;
        this.jobs = jobs;
        this.stop = stop;
        this.sleeper = sleeper;
        this.log = log;
    }

    @Override
    public void run() {
        while (!stop.isStopped() && !Thread.currentThread().isInterrupted()) {
            Optional<Received> received;
            try {
                // The OCR result is the only type of the results queue; any other message is logged and deleted (0012).
                received = queues.receive(resultsQueueUrl, OcrResult.class);
            } catch (Throwable e) {
                if (Thread.currentThread().isInterrupted() || stop.isStopped()) {
                    return; // the manager is ending, and the interrupt ended the long poll
                }
                if (stop.stopIfWillNotChange(e, "the results queue")) {
                    log.error("stopping: " + stop.reason() + " (the receive failed)");
                    return;
                }
                log.error("receiving from the results queue failed (" + e.getClass().getName() + "); trying again in "
                        + PAUSE_AFTER_FAILED_RECEIVE.toSeconds() + " seconds: " + e.getMessage());
                try {
                    sleeper.sleep(PAUSE_AFTER_FAILED_RECEIVE);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
            received.ifPresent(r -> {
                OcrResult result = (OcrResult) r.message();
                String handle = r.receiptHandle();
                actors.submit(result.taskId(), () -> jobs.record(result, handle));
            });
        }
    }
}
