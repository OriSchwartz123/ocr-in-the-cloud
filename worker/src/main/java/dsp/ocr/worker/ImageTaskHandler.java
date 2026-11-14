package dsp.ocr.worker;

import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.OcrResult;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Received;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Storage;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Handles one received image task on one thread, from the check of the receive count to the delete or the release
 * (design D3, 0007). The order of the calls is the point of this class: upload, send, and only then delete, so that a
 * crash in between makes a duplicate and never a lost result.
 *
 * <p>The processor is {@code ImageProcessor::process}, as a function so that a test can make it throw. It never throws: every failure of a call is classified as in design D6. A failure that will not change is
 * signalled to {@link WorkerStop}, and the message is then left to return by its visibility timeout.
 */
final class ImageTaskHandler {
    /** A message received more than this many times ends with an error result (0007). */
    static final int MAX_ATTEMPTS = 3;
    static final String TOO_MANY_ATTEMPTS = "failed after " + MAX_ATTEMPTS + " attempts";

    private final Queues queues;
    private final Storage storage;
    private final String bucket;
    private final String workerQueueUrl;
    private final String resultsQueueUrl;
    private final Function<String, ImageOutcome> processor;
    private final Extender extender;
    private final WorkerStop stop;
    private final WorkerLog log;
    private final Supplier<ImageTimes> times;

    ImageTaskHandler(Queues queues, Storage storage, String bucket, String workerQueueUrl, String resultsQueueUrl,
                     Function<String, ImageOutcome> processor, Extender extender, WorkerStop stop, WorkerLog log) {
        this(queues, storage, bucket, workerQueueUrl, resultsQueueUrl, processor, () -> ImageTimes.UNKNOWN, extender, stop, log);
    }

    /** {@code times} gives the times of the call of {@code processor} that just ended, on the same thread (0024). */
    ImageTaskHandler(Queues queues, Storage storage, String bucket, String workerQueueUrl, String resultsQueueUrl,
                     Function<String, ImageOutcome> processor, Supplier<ImageTimes> times, Extender extender,
                     WorkerStop stop, WorkerLog log) {
        this.times = times;
        this.queues = queues;
        this.storage = storage;
        this.bucket = bucket;
        this.workerQueueUrl = workerQueueUrl;
        this.resultsQueueUrl = resultsQueueUrl;
        this.processor = processor;
        this.extender = extender;
        this.stop = stop;
        this.log = log;
    }

    void handle(Received received) {
        ImageTask task = (ImageTask) received.message();
        String handle = received.receiptHandle();
        try {
            if (received.receiveCount() > MAX_ATTEMPTS) {
                tooManyAttempts(received, task);
                return;
            }
            extender.register(workerQueueUrl, handle, task);
            ImageOutcome outcome = processor.apply(task.link());
            // One info line for every processing of an image, whatever the outcome (0024).
            log.info("image " + task.taskId() + " line " + task.lineNumber() + ": " + describe(outcome) + ", "
                    + times.get().describe());
            // The outcome type is sealed with exactly these three cases (Java 17 has no pattern switch).
            if (outcome instanceof ImageOutcome.Success success) {
                succeeded(received, task, success.text());
            } else if (outcome instanceof ImageOutcome.PermanentError error) {
                sendThenDelete(received, task,
                        OcrResult.error(task.taskId(), task.lineNumber(), task.link(), error.description()));
            } else {
                ImageOutcome.TransientError error = (ImageOutcome.TransientError) outcome;
                log.warn("transient error, the message is released (" + Extender.describe(task) + "): " + error.reason());
                release(received, task);
            }
        } catch (Throwable bug) {
            // The thread must not die on one message (design D6); ImageProcessor already turns every error of an image
            // into an outcome, so this is a bug in the worker's own code.
            log.error("unexpected failure while handling a message (" + Extender.describe(task) + ")", bug);
            release(received, task);
        }
    }

    private static String describe(ImageOutcome outcome) {
        if (outcome instanceof ImageOutcome.Success) {
            return "success";
        }
        return outcome instanceof ImageOutcome.PermanentError ? "permanent error" : "transient error";
    }

    private void tooManyAttempts(Received received, ImageTask task) {
        sendThenDelete(received, task, OcrResult.error(task.taskId(), task.lineNumber(), task.link(), TOO_MANY_ATTEMPTS));
    }

    private void succeeded(Received received, ImageTask task, String text) {
        S3Location location = new S3Location(bucket, "tasks/" + task.taskId() + "/texts/" + task.lineNumber() + ".txt");
        if (stopped(received)) {
            return;
        }
        try {
            storage.uploadText(location, text);
        } catch (Throwable e) {
            failedBeforeDelete(received, task, "uploading the text", e);
            return;
        }
        sendThenDelete(received, task, OcrResult.success(task.taskId(), task.lineNumber(), task.link(), location));
    }

    /** Sends the result, then deletes the task; a failed send releases the task instead (0007, design D6). */
    private void sendThenDelete(Received received, ImageTask task, OcrResult result) {
        if (stopped(received)) {
            return;
        }
        try {
            queues.send(resultsQueueUrl, result);
        } catch (Throwable e) {
            failedBeforeDelete(received, task, "sending the result", e);
            return;
        }
        delete(received, task);
    }

    /** Once the worker is stopped it makes no more calls: the message returns by its visibility timeout (design D6). */
    private boolean stopped(Received received) {
        if (stop.isStopped()) {
            extender.remove(received.receiptHandle());
            return true;
        }
        return false;
    }

    private void failedBeforeDelete(Received received, ImageTask task, String what, Throwable e) {
        if (stop.stopIfWillNotChange(e)) {
            extender.remove(received.receiptHandle());
            log.error("stopping: " + stop.reason() + " (" + what + " failed, " + Extender.describe(task) + ")");
            return; // nothing is released: the message returns by its visibility timeout (0007)
        }
        log.error(what + " failed, the message is released (" + Extender.describe(task) + ")", e);
        release(received, task);
    }

    private void delete(Received received, ImageTask task) {
        extender.remove(received.receiptHandle());
        if (stop.isStopped()) {
            return;
        }
        try {
            queues.delete(workerQueueUrl, received.receiptHandle());
        } catch (Throwable e) {
            afterFailedHandleCall("deleting the message", task, e);
        }
    }

    private void release(Received received, ImageTask task) {
        extender.remove(received.receiptHandle());
        if (stop.isStopped()) {
            return;
        }
        try {
            queues.release(workerQueueUrl, received.receiptHandle());
        } catch (Throwable e) {
            afterFailedHandleCall("releasing the message", task, e);
        }
    }

    /** A failed delete or release: logged and nothing more, except a failure that will not change (design D6). */
    private void afterFailedHandleCall(String what, ImageTask task, Throwable e) {
        if (AwsErrors.isReceiptHandleCallError(e)) {
            log.warn(what + " failed because its receipt handle is no longer valid; the message is not touched again ("
                    + Extender.describe(task) + "): " + e.getClass().getSimpleName());
        } else if (stop.stopIfWillNotChange(e)) {
            log.error("stopping: " + stop.reason() + " (" + what + " failed, " + Extender.describe(task) + ")");
        } else {
            log.error(what + " failed; it returns by its visibility timeout (" + Extender.describe(task) + ")", e);
        }
    }
}
