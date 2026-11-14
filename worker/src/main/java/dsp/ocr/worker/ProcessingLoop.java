package dsp.ocr.worker;

import dsp.ocr.common.ImageTask;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Received;
import java.time.Duration;
import java.util.Optional;

/**
 * The loop of one processing thread (design D4): receive one image task, handle it to the end, again. It ends when
 * the worker is stopped or its thread is interrupted. A failed receive is logged and the thread waits before the next
 * one; a failure that will not change signals the stop (design D6, 0021).
 */
final class ProcessingLoop implements Runnable {
    /** The wait after a failed receive (0021): one long-polling period. */
    static final Duration PAUSE_AFTER_FAILED_RECEIVE = Duration.ofSeconds(20);

    private final Queues queues;
    private final String workerQueueUrl;
    private final ImageTaskHandler handler;
    private final WorkerStop stop;
    private final Sleeper sleeper;
    private final WorkerLog log;

    ProcessingLoop(Queues queues, String workerQueueUrl, ImageTaskHandler handler, WorkerStop stop, Sleeper sleeper,
                   WorkerLog log) {
        this.queues = queues;
        this.workerQueueUrl = workerQueueUrl;
        this.handler = handler;
        this.stop = stop;
        this.sleeper = sleeper;
        this.log = log;
    }

    @Override
    public void run() {
        while (!stop.isStopped() && !Thread.currentThread().isInterrupted()) {
            Optional<Received> received;
            try {
                // The image task is the only type of the worker queue; any other message is logged and deleted (0012).
                received = queues.receive(workerQueueUrl, ImageTask.class);
            } catch (Throwable e) {
                if (Thread.currentThread().isInterrupted() || stop.isStopped()) {
                    return; // the worker is ending, and the interrupt ended the long poll
                }
                if (stop.stopIfWillNotChange(e)) {
                    log.error("stopping: " + stop.reason() + " (the receive failed)");
                    return;
                }
                log.error("receiving failed (" + e.getClass().getName() + "); trying again in "
                        + PAUSE_AFTER_FAILED_RECEIVE.toSeconds() + " seconds: " + e.getMessage());
                try {
                    sleeper.sleep(PAUSE_AFTER_FAILED_RECEIVE);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                continue;
            }
            received.ifPresent(handler::handle);
        }
    }
}
