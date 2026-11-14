package dsp.ocr.common;

import java.util.Set;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;

/** Recognizes the two AWS errors that callers treat differently from a network failure (design D7). */
public final class AwsErrors {
    /**
     * The error codes of expired credentials. EXPECTED, NOT VERIFIED: task 8.3 of sqs-s3-plumbing checks the real
     * codes of SQS and S3 and updates this set and its test if a code is different (0020).
     */
    static final Set<String> EXPIRED_CREDENTIALS_CODES = Set.of("ExpiredToken");

    private AwsErrors() {
    }

    /** True if the exception, or one of its causes, is an AWS error with a code of expired credentials. */
    public static boolean isExpiredCredentials(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof AwsServiceException e && e.awsErrorDetails() != null
                    && EXPIRED_CREDENTIALS_CODES.contains(e.awsErrorDetails().errorCode())) {
                return true;
            }
        }
        return false;
    }

    /** True if the exception, or one of its causes, is SQS's modeled "queue does not exist" exception. */
    public static boolean isQueueMissing(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof QueueDoesNotExistException) {
                return true;
            }
        }
        return false;
    }
}
