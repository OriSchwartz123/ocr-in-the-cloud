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

    /**
     * The error codes of a permanent access failure (0020): a code that a retry cannot change. Each is on the AWS
     * pages of errors: SQS "Common errors" (AccessDeniedException, NotAuthorized, InvalidClientTokenId) and the S3
     * "Error" reference (AccessDenied, InvalidAccessKeyId, SignatureDoesNotMatch: a wrong secret key). UnrecognizedClientException is on neither page.
     */
    static final Set<String> PERMANENT_ACCESS_CODES = Set.of(
            "AccessDenied", "AccessDeniedException", "NotAuthorized", "InvalidAccessKeyId", "InvalidClientTokenId",
            "SignatureDoesNotMatch");

    private AwsErrors() {
    }

    /** True if the exception, or one of its causes, is an AWS error with a code of a permanent access failure. */
    public static boolean isPermanentAccessFailure(Throwable error) {
        return hasCode(error, PERMANENT_ACCESS_CODES);
    }

    /** True for expired credentials and for a permanent access failure: the run stops and sends nothing more (0020). */
    public static boolean isCredentialsOrAccessFailure(Throwable error) {
        return isExpiredCredentials(error) || isPermanentAccessFailure(error);
    }

    private static boolean hasCode(Throwable error, Set<String> codes) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof AwsServiceException e && e.awsErrorDetails() != null
                    && codes.contains(e.awsErrorDetails().errorCode())) {
                return true;
            }
        }
        return false;
    }

    /** True if the exception, or one of its causes, is an AWS error with a code of expired credentials. */
    public static boolean isExpiredCredentials(Throwable error) {
        return hasCode(error, EXPIRED_CREDENTIALS_CODES);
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
