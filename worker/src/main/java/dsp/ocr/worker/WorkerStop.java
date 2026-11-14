package dsp.ocr.worker;

import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.FailureStop;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The shared signal that a failure that will not change has happened (design D6, 0021): the worker queue or the results
 * queue is gone, or the credentials cannot work any more. The first reason wins. Safe for several threads.
 */
final class WorkerStop implements FailureStop {
    private final CountDownLatch latch = new CountDownLatch(1);
    private final AtomicReference<String> reason = new AtomicReference<>();

    void stop(String why) {
        if (reason.compareAndSet(null, why)) {
            latch.countDown();
        }
    }

    /**
     * Signals a stop if the exception is a failure that will not change (0020, 0021), and says whether it did. An error
     * of a receipt handle is never one (0021): it is a harmless race, checked first so that no code of a failure that
     * will not change can ever catch it.
     */
    @Override
    public boolean stopIfWillNotChange(Throwable error) {
        if (AwsErrors.isReceiptHandleError(error)) {
            return false;
        }
        if (AwsErrors.isQueueMissing(error)) {
            stop("the worker queue or the results queue does not exist: the queues of its manager are gone");
            return true;
        }
        if (AwsErrors.isExpiredCredentials(error)) {
            stop("the AWS credentials have expired");
            return true;
        }
        if (AwsErrors.isPermanentAccessFailure(error)) {
            stop("AWS refuses the worker's access (a permanent access failure); check the permissions of its credentials");
            return true;
        }
        return false;
    }

    boolean isStopped() {
        return reason.get() != null;
    }

    /** The reason of the stop, or null if the worker was not stopped. */
    @Override
    public String reason() {
        return reason.get();
    }

    void await() throws InterruptedException {
        latch.await();
    }

    /** True if the stop happened within the time. */
    boolean await(Duration time) throws InterruptedException {
        return latch.await(time.toMillis(), TimeUnit.MILLISECONDS);
    }
}
