package dsp.ocr.manager;

import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.FailureStop;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The two reasons for the manager to end (0022, design D10, D11): a failure that will not change (a missing queue,
 * expired credentials, a permanent access failure), which ends it with status 1, and a shutdown on {@code terminate},
 * which ends it with status 0 after its tasks are done. The first failure wins. Safe for several threads.
 */
final class ManagerStop implements FailureStop {
    private final CountDownLatch ended = new CountDownLatch(1);
    private final AtomicReference<String> reason = new AtomicReference<>();
    private final AtomicReference<String> trigger = new AtomicReference<>();
    private volatile boolean shutdownRequested;

    void stop(String why) {
        if (reason.compareAndSet(null, why)) {
            ended.countDown();
        }
    }

    /**
     * Signals a stop if the exception is a failure that will not change (0020, 0022), and says whether it did.
     * {@code queue} names the queue of the call, for the message, for example "the results queue". An error of a receipt
     * handle is never one (0021). A missing response queue is never passed here: it is the case of 0001 and 0006.
     */
    boolean stopIfWillNotChange(Throwable error, String queue) {
        if (AwsErrors.isReceiptHandleError(error)) {
            return false;
        }
        if (AwsErrors.isQueueMissing(error)) {
            stop(queue + " does not exist: the manager cannot go on without it");
            return true;
        }
        if (AwsErrors.isExpiredCredentials(error)) {
            stop("the AWS credentials have expired");
            return true;
        }
        if (AwsErrors.isPermanentAccessFailure(error)) {
            stop("AWS refuses the manager's access (a permanent access failure); check the permissions of its credentials");
            return true;
        }
        return false;
    }

    /** For the extender, which only calls the shared input queue, where the task messages are. */
    @Override
    public boolean stopIfWillNotChange(Throwable error) {
        return stopIfWillNotChange(error, "the shared input queue");
    }

    /**
     * Asks for the shutdown (0008): the manager finishes its tasks and ends with status 0. The three triggers (the tag that
     * the client writes, a {@code terminate} message, and no clients) all come here, and the first one wins: a later request
     * changes nothing. Returns whether this request was the first, so that the caller logs it once.
     */
    boolean requestShutdown(String why) {
        if (!trigger.compareAndSet(null, why)) {
            return false;
        }
        shutdownRequested = true;
        ended.countDown();
        return true;
    }

    /** What started the shutdown, or null if it was not requested. */
    String shutdownTrigger() {
        return trigger.get();
    }

    boolean isShutdownRequested() {
        return shutdownRequested;
    }

    boolean isStopped() {
        return reason.get() != null;
    }

    /** The reason of the stop, or null if the manager was not stopped by a failure. */
    @Override
    public String reason() {
        return reason.get();
    }

    /** Waits until the manager has a reason to end: a failure, or a shutdown. */
    void await() throws InterruptedException {
        ended.await();
    }
}
