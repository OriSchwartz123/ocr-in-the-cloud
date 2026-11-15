package dsp.ocr.manager;

import dsp.ocr.common.InputFile;
import dsp.ocr.common.SummaryLine;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The state of one active task: what it still has to send, which lines it waits for, and the summary lines recorded so
 * far (0005, 0017). Only the jobs of this task read or write it, one at a time and in order (the sequence of
 * {@link TaskActors}), so it has no lock of its own. The one exception is the receipt handle, which the input thread
 * may replace when the same task message is received again (0022), and which the extender and the finish job read.
 */
final class Task {
    final UUID id;
    final String responseQueueUrl;
    private volatile String receiptHandle;

    /** The links whose image tasks are not sent yet, in line order. */
    final ArrayDeque<InputFile.Line> toSend = new ArrayDeque<>();
    /** The line numbers that have an image task: a result is accepted only for these. */
    final Set<Integer> linkLines = new HashSet<>();
    /** The line numbers still waiting for a result. */
    final Set<Integer> awaiting = new HashSet<>();
    /** The summary lines so far, sorted by line number: the error lines of invalid lines, and a line per result. */
    final TreeMap<Integer, SummaryLine> lines = new TreeMap<>();
    /** True while a try again of the finish is waiting for its time, so that no second one is started. */
    boolean finishPending;
    /**
     * During a shutdown (0008): every result of this task has arrived, and its summary file and done message wait until the
     * manager has terminated its workers. Written by the job of the task, read by the thread of the shutdown.
     */
    volatile boolean resultsComplete;
    /** Set by the shutdown when the workers are terminated: from then on the finish of this task may go on. */
    volatile boolean finishReleased;

    Task(UUID id, String responseQueueUrl, String receiptHandle) {
        this.id = id;
        this.responseQueueUrl = responseQueueUrl;
        this.receiptHandle = receiptHandle;
    }

    String receiptHandle() {
        return receiptHandle;
    }

    void receiptHandle(String handle) {
        this.receiptHandle = handle;
    }

    /** Every image task is sent and every line has a result: the summary file can be written (0006). */
    boolean isComplete() {
        return toSend.isEmpty() && awaiting.isEmpty();
    }
}
