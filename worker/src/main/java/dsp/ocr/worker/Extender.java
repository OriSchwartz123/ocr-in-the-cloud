package dsp.ocr.worker;

import dsp.ocr.common.ImageTask;
import dsp.ocr.common.Queues;
import java.time.Duration;

/**
 * The worker's extender: the shared {@link dsp.ocr.common.Extender} of {@code common} (0021, 0022), with the description
 * of an image task (its link, task ID and line) built here, and the limit of 5 minutes per message that only the worker has.
 */
final class Extender implements AutoCloseable {
    private final dsp.ocr.common.Extender shared;

    /** The times are parameters: the product passes the constants of 0007 and 0021, the tests pass milliseconds. */
    Extender(Queues queues, WorkerStop stop, WorkerLog log, Duration interval, int timeoutSeconds, Duration limit) {
        this.shared = new dsp.ocr.common.Extender(queues, stop, log, interval, timeoutSeconds, limit);
    }

    static String describe(ImageTask task) {
        return "link " + task.link() + ", task ID " + task.taskId() + ", line " + task.lineNumber();
    }

    void register(String queueUrl, String receiptHandle, ImageTask task) {
        shared.register(queueUrl, receiptHandle, describe(task));
    }

    void remove(String receiptHandle) {
        shared.remove(receiptHandle);
    }

    @Override
    public void close() {
        shared.close();
    }
}
