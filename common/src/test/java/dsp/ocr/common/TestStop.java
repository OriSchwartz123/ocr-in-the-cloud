package dsp.ocr.common;

import java.util.concurrent.atomic.AtomicReference;

/** A {@link FailureStop} for tests of the shared classes: it stops for the failures of 0021 and records the reason. */
public final class TestStop implements FailureStop {
    private final AtomicReference<String> reason = new AtomicReference<>();

    @Override
    public boolean stopIfWillNotChange(Throwable error) {
        if (AwsErrors.isReceiptHandleError(error)) {
            return false;
        }
        if (AwsErrors.isQueueMissing(error)) {
            reason.compareAndSet(null, "a queue does not exist");
            return true;
        }
        if (AwsErrors.isExpiredCredentials(error)) {
            reason.compareAndSet(null, "the AWS credentials have expired");
            return true;
        }
        if (AwsErrors.isPermanentAccessFailure(error)) {
            reason.compareAndSet(null, "AWS refuses the access (a permanent access failure)");
            return true;
        }
        return false;
    }

    public boolean isStopped() {
        return reason.get() != null;
    }

    @Override
    public String reason() {
        return reason.get();
    }
}
