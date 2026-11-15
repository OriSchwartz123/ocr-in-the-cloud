package dsp.ocr.manager;

import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.Done;
import dsp.ocr.common.Extender;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.InputFile;
import dsp.ocr.common.Log;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.OcrResult;
import dsp.ocr.common.Queues;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Storage;
import dsp.ocr.common.SummaryLine;
import dsp.ocr.common.SummaryLineCodec;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

/**
 * The jobs of a task (design D6, D7, D8, D16): starting it, sending its image tasks, recording a result, and finishing
 * it. Every job of one task runs through {@link TaskActors}, one at a time and in order, so the state of a {@link Task}
 * needs no lock. A job catches the failures of its calls and decides what the manager does (0022); what it lets out is
 * a bug, which the pool logs.
 */
final class TaskJobs {
    /** The links whose image tasks one job sends before it hands the next job over (0022), so that results get a turn. */
    static final int LINKS_PER_SEND_JOB = 50;
    /** How many receives a task message may have before a read of the input file that keeps failing ends the task (0007, 0022). */
    static final int MAX_RECEIVES_OF_A_TASK = 3;

    private enum Sent { SENT, RESPONSE_QUEUE_GONE, FAILED }

    private final Queues queues;
    private final Storage storage;
    private final String bucket;
    private final String inputQueueUrl;
    private final String workerQueueUrl;
    private final String resultsQueueUrl;
    private final Tasks tasks;
    private final TaskActors actors;
    private final Extender extender;
    private final ManagerStop stop;
    private final Log log;
    private final Duration retryDelay;
    private final Runnable afterSplit;
    private final SummaryLineCodec summaryCodec = new SummaryLineCodec();

    TaskJobs(Queues queues, Storage storage, String bucket, String inputQueueUrl, String workerQueueUrl,
             String resultsQueueUrl, Tasks tasks, TaskActors actors, Extender extender, ManagerStop stop, Log log,
             Duration retryDelay) {
        this(queues, storage, bucket, inputQueueUrl, workerQueueUrl, resultsQueueUrl, tasks, actors, extender, stop, log,
                retryDelay, () -> { });
    }

    /**
     * {@code afterSplit} runs when the last image task of a new task has been sent (ec2-deployment, 0003): the manager asks
     * its scaling thread to compute the target now. It runs in the thread of the job and must not throw or wait.
     */
    TaskJobs(Queues queues, Storage storage, String bucket, String inputQueueUrl, String workerQueueUrl,
             String resultsQueueUrl, Tasks tasks, TaskActors actors, Extender extender, ManagerStop stop, Log log,
             Duration retryDelay, Runnable afterSplit) {
        this.afterSplit = afterSplit;
        this.queues = queues;
        this.storage = storage;
        this.bucket = bucket;
        this.inputQueueUrl = inputQueueUrl;
        this.workerQueueUrl = workerQueueUrl;
        this.resultsQueueUrl = resultsQueueUrl;
        this.tasks = tasks;
        this.actors = actors;
        this.extender = extender;
        this.stop = stop;
        this.log = log;
        this.retryDelay = retryDelay;
    }

    // ---- Starting a task (D6, D16)

    /**
     * The first job of a new task. The caller took a place for it and registered its message with the extender. Every
     * path ends with the place kept by the task (in {@link Tasks}) or given back.
     */
    void start(NewTask newTask, String receiptHandle, int receiveCount) {
        UUID id = newTask.taskId();
        Task known = tasks.get(id);
        if (known != null) {
            // The same task message again (0022): no second split, no second place, and the new handle from now on.
            extender.remove(known.receiptHandle());
            known.receiptHandle(receiptHandle);
            tasks.releasePlace();
            log.info("task " + id + " was received again; it is not split again and keeps its one place");
            return;
        }
        Optional<byte[]> bytes;
        try {
            bytes = storage.readBytes(newTask.inputFile());
        } catch (Throwable e) {
            readFailed(newTask, receiptHandle, receiveCount, e);
            return;
        }
        if (bytes.isEmpty()) {
            S3Location file = newTask.inputFile();
            log.error("task " + id + ": the input file " + file.bucket() + "/" + file.key() + " does not exist");
            endWithoutTask(newTask, receiptHandle, "input file not found: " + file.bucket() + "/" + file.key());
            return;
        }
        Task task = new Task(id, newTask.responseQueueUrl(), receiptHandle);
        for (InputFile.Line line : InputFile.parse(bytes.get())) {
            if (line.valid()) {
                task.toSend.add(line);
                task.linkLines.add(line.lineNumber());
                task.awaiting.add(line.lineNumber());
            } else {
                task.lines.put(line.lineNumber(), SummaryLine.error(line.lineNumber(), line.link(), InputFile.INVALID_UTF8));
            }
        }
        // In the map before the first image task is sent, so that a result that comes at once finds its task.
        tasks.add(task);
        log.info("task " + id + " started: " + task.toSend.size() + " image task(s) to send, " + task.lines.size()
                + " line(s) that are not valid UTF-8");
        if (task.toSend.isEmpty()) {
            finishIfComplete(task);
        } else {
            actors.submit(id, () -> sendNext(id));
        }
    }

    private void readFailed(NewTask newTask, String receiptHandle, int receiveCount, Throwable e) {
        UUID id = newTask.taskId();
        if (stop.stopIfWillNotChange(e, "the shared input queue")) {
            log.error("stopping: " + stop.reason() + " (reading the input file of task " + id + " failed)");
            return;
        }
        if (receiveCount > MAX_RECEIVES_OF_A_TASK) {
            log.error("task " + id + ": reading the input file failed on every one of " + MAX_RECEIVES_OF_A_TASK
                    + " attempts; the task ends with an error", e);
            endWithoutTask(newTask, receiptHandle,
                    "input file could not be read after " + MAX_RECEIVES_OF_A_TASK + " attempts: " + e.getClass().getSimpleName());
            return;
        }
        log.warn("task " + id + ": reading the input file failed (" + e.getClass().getName() + "); the task message is released "
                + "(receive " + receiveCount + ")");
        extender.remove(receiptHandle);
        release(receiptHandle, "task " + id);
        tasks.releasePlace();
    }

    /** Ends a task that never got into the map: the client gets a done message with the error, and the message is deleted (D16). */
    private void endWithoutTask(NewTask newTask, String receiptHandle, String description) {
        UUID id = newTask.taskId();
        Sent sent = sendDone(id, newTask.responseQueueUrl(), Done.error(id, description));
        if (stop.isStopped()) {
            return;
        }
        if (sent == Sent.FAILED) {
            // The task message returns, and the task is tried again: the client still waits for its answer.
            log.warn("task " + id + ": the done message with the error could not be sent; the task message is released");
            extender.remove(receiptHandle);
            release(receiptHandle, "task " + id);
            tasks.releasePlace();
            return;
        }
        if (sent == Sent.RESPONSE_QUEUE_GONE) {
            deleteTaskFolder(id);
        }
        extender.remove(receiptHandle);
        deleteTaskMessage(receiptHandle, "task " + id);
        tasks.releasePlace();
    }

    // ---- Sending the image tasks (D6)

    /** Sends the image tasks of the next {@value #LINKS_PER_SEND_JOB} links, then hands the next send job over. */
    void sendNext(UUID taskId) {
        Task task = tasks.get(taskId);
        if (task == null) {
            return; // given up since this job was handed over
        }
        int sent = 0;
        while (sent < LINKS_PER_SEND_JOB && !task.toSend.isEmpty()) {
            InputFile.Line line = task.toSend.peek();
            try {
                queues.send(workerQueueUrl, new ImageTask(taskId, line.lineNumber(), line.link()));
            } catch (Throwable e) {
                sendFailed(task, line.lineNumber(), e);
                return;
            }
            task.toSend.poll();
            sent++;
        }
        if (!task.toSend.isEmpty()) {
            actors.submit(taskId, () -> sendNext(taskId));
        } else {
            afterSplit.run();
            finishIfComplete(task);
        }
    }

    private void sendFailed(Task task, int lineNumber, Throwable e) {
        if (stop.stopIfWillNotChange(e, "the worker queue")) {
            log.error("stopping: " + stop.reason() + " (sending the image task of line " + lineNumber + " of task " + task.id + " failed)");
            return;
        }
        log.error("task " + task.id + ": sending the image task of line " + lineNumber
                + " failed after the SDK's retries; the task is given up and its message is released", e);
        giveUp(task);
    }

    /** The task is no longer active: its message is not extended any more, it is released so the task is split again, and its place is free. */
    private void giveUp(Task task) {
        if (!tasks.end(task.id)) {
            return;
        }
        extender.remove(task.receiptHandle());
        release(task.receiptHandle(), "task " + task.id);
    }

    // ---- Recording a result (D7)

    /** Records a result and only then deletes its message (0007); finishes the task if this was its last result. */
    void record(OcrResult result, String receiptHandle) {
        Task task = tasks.get(result.taskId());
        if (task == null) {
            log.warn("a result for task " + result.taskId() + ", line " + result.lineNumber()
                    + " matches no active task (a late duplicate, or a task that was given up); it is deleted");
            deleteResult(receiptHandle, result);
            return;
        }
        if (!task.linkLines.contains(result.lineNumber())) {
            log.error("a result for task " + result.taskId() + " has line " + result.lineNumber()
                    + ", which the task does not have; it is deleted");
            deleteResult(receiptHandle, result);
            return;
        }
        task.lines.put(result.lineNumber(), summaryLineOf(result));
        task.awaiting.remove(result.lineNumber());
        deleteResult(receiptHandle, result);
        finishIfComplete(task);
    }

    private static SummaryLine summaryLineOf(OcrResult result) {
        return result.success()
                ? SummaryLine.success(result.lineNumber(), result.link(), result.textLocation())
                : SummaryLine.error(result.lineNumber(), result.link(), result.errorDescription());
    }

    private void deleteResult(String receiptHandle, OcrResult result) {
        try {
            queues.delete(resultsQueueUrl, receiptHandle);
        } catch (Throwable e) {
            afterFailedCall(e, "the results queue", "deleting the result of line " + result.lineNumber() + " of task "
                    + result.taskId(), "it returns as a harmless duplicate");
        }
    }

    // ---- Finishing a task (D8)

    private void finishIfComplete(Task task) {
        if (task.isComplete() && !task.finishPending) {
            finish(task);
        }
    }

    /** Writes the summary file, sends the done message, and only then deletes the task message and frees the place (0007). */
    void finish(Task task) {
        if (stop.isStopped() || tasks.get(task.id) != task) {
            return;
        }
        if (tasks.holdingFinishes() && !task.finishReleased) {
            // A shutdown is running (0008): the results are all here, and the summary file and the done message wait until
            // the workers are terminated. The shutdown releases this job then.
            task.resultsComplete = true;
            log.info("task " + task.id + ": every result has arrived; its summary file and done message wait for the shutdown");
            return;
        }
        S3Location summary = new S3Location(bucket, "tasks/" + task.id + "/summary.jsonl");
        try {
            storage.uploadText(summary, summaryText(task));
        } catch (Throwable e) {
            finishFailed(task, e, "writing the summary file");
            return;
        }
        Sent sent = sendDone(task.id, task.responseQueueUrl, new Done(task.id, summary));
        if (sent == Sent.FAILED) {
            finishFailed(task, null, "sending the done message");
            return;
        }
        if (sent == Sent.RESPONSE_QUEUE_GONE) {
            deleteTaskFolder(task.id);
        }
        extender.remove(task.receiptHandle());
        deleteTaskMessage(task.receiptHandle(), "task " + task.id);
        tasks.end(task.id);
        log.info("task " + task.id + " finished");
    }

    /**
     * The shutdown has terminated the workers (0008): every active task may now write its summary file and send its done
     * message, each in its own sequence as usual.
     */
    void releaseFinishes() {
        for (Task task : tasks.activeTasks()) {
            task.finishReleased = true;
            actors.submit(task.id, () -> finish(task));
        }
    }

    private String summaryText(Task task) {
        StringBuilder text = new StringBuilder();
        for (SummaryLine line : task.lines.values()) {
            text.append(summaryCodec.encode(line)).append('\n');
        }
        return text.toString();
    }

    private void finishFailed(Task task, Throwable e, String what) {
        if (e != null && stop.stopIfWillNotChange(e, "the shared input queue")) {
            log.error("stopping: " + stop.reason() + " (" + what + " failed for task " + task.id + ")");
            return;
        }
        log.warn("task " + task.id + ": " + what + " failed; it is tried again in " + retryDelay.toSeconds()
                + " seconds, and the task message is still extended" + (e == null ? "" : ": " + e));
        task.finishPending = true;
        actors.submitLater(task.id, () -> {
            task.finishPending = false;
            finish(task);
        }, retryDelay);
    }

    /**
     * Sends a done message. A response queue that does not exist is an expected case (0001, 0006), checked before the
     * classification of a failure that will not change, so that it never stops the manager (0022).
     */
    private Sent sendDone(UUID taskId, String responseQueueUrl, Done done) {
        try {
            queues.send(responseQueueUrl, done);
            return Sent.SENT;
        } catch (Throwable e) {
            if (AwsErrors.isQueueMissing(e)) {
                log.warn("task " + taskId + ": the response queue does not exist (the client was answered by another manager); "
                        + "its folder in S3 is deleted");
                return Sent.RESPONSE_QUEUE_GONE;
            }
            if (stop.stopIfWillNotChange(e, "the response queue")) {
                log.error("stopping: " + stop.reason() + " (sending the done message of task " + taskId + " failed)");
            } else {
                log.error("task " + taskId + ": sending the done message failed after the SDK's retries (" + e.getClass().getName() + ")", e);
            }
            return Sent.FAILED;
        }
    }

    private void deleteTaskFolder(UUID taskId) {
        try {
            storage.deleteFolder(bucket, "tasks/" + taskId + "/");
        } catch (Throwable e) {
            log.error("task " + taskId + ": deleting its folder in S3 failed; the cleanup script removes what is left", e);
        }
    }

    // ---- The task message on the shared input queue

    private void deleteTaskMessage(String receiptHandle, String what) {
        try {
            queues.delete(inputQueueUrl, receiptHandle);
        } catch (Throwable e) {
            afterFailedCall(e, "the shared input queue", "deleting the message of " + what, "it returns to the queue");
        }
    }

    private void release(String receiptHandle, String what) {
        try {
            queues.release(inputQueueUrl, receiptHandle);
        } catch (Throwable e) {
            afterFailedCall(e, "the shared input queue", "releasing the message of " + what, "it returns by its visibility timeout");
        }
    }

    /** The one handling of a failed delete or release: a receipt handle error is a harmless race (0021); a failure that will not change stops the manager (0022). */
    private void afterFailedCall(Throwable e, String queue, String action, String consequence) {
        if (AwsErrors.isReceiptHandleCallError(e)) {
            log.warn(action + ": the receipt handle is no longer valid (" + e.getClass().getSimpleName() + "), a harmless race");
        } else if (stop.stopIfWillNotChange(e, queue)) {
            log.error("stopping: " + stop.reason() + " (" + action + " failed)");
        } else {
            log.error(action + " failed (" + e.getClass().getName() + "); " + consequence, e);
        }
    }
}
