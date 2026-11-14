package dsp.ocr.common;

import java.util.Set;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;

/** Recognizes the two AWS errors that callers treat differently from a network failure (design D7). */
public final class AwsErrors {
    /**
     * The error codes of expired credentials. VERIFIED on 2026-11-14 against the real SQS ({@code ListQueues}, HTTP
     * 403) and S3 ({@code ListBuckets}, HTTP 400) with SDK 2.57.0: both return {@code ExpiredToken}
     * (docs/experiments/aws-environment-test.md, 0020).
     */
    static final Set<String> EXPIRED_CREDENTIALS_CODES = Set.of("ExpiredToken");

    /**
     * The error codes of a permanent access failure (0020): a code that a retry cannot change. Each is on the AWS
     * pages of errors: SQS "Common errors" (AccessDeniedException, NotAuthorized, InvalidClientTokenId) and the S3
     * "Error" reference (AccessDenied, InvalidAccessKeyId, SignatureDoesNotMatch: a wrong secret key). UnrecognizedClientException is on neither page.
     * UnauthorizedOperation is EC2's code of a missing permission, from its list of common client errors (0020, "EC2's code of a
     * missing permission").
     */
    static final Set<String> PERMANENT_ACCESS_CODES = Set.of(
            "AccessDenied", "AccessDeniedException", "NotAuthorized", "InvalidAccessKeyId", "InvalidClientTokenId",
            "SignatureDoesNotMatch", "UnauthorizedOperation");

    /**
     * The error codes of a receipt handle that is no longer valid (0021). Both are on the SQS API reference of
     * ChangeMessageVisibility (HTTP 400): ReceiptHandleIsInvalid (also of DeleteMessage) and MessageNotInflight.
     * The code of a handle that has expired is not documented; task 9.1 of worker-loop records it on AWS, and it is
     * added here only after the student approves it.
     */
    static final Set<String> RECEIPT_HANDLE_CODES = Set.of("ReceiptHandleIsInvalid", "MessageNotInflight");

    /**
     * The code that the real SQS gave in task 9.1 of worker-loop (2026-11-14) for a ChangeMessageVisibility with the
     * receipt handle of a deleted message: InvalidParameterValue, HTTP 400. It is on no documented list, and is a
     * receipt handle error only in a call whose one parameter that can be invalid is the handle (0021).
     */
    static final String INVALID_HANDLE_IN_HANDLE_CALL = "InvalidParameterValue";

    private AwsErrors() {
    }

    /** True if the exception, or one of its causes, is an AWS error with a code of a permanent access failure. */
    public static boolean isPermanentAccessFailure(Throwable error) {
        return hasCode(error, PERMANENT_ACCESS_CODES);
    }

    /**
     * True if the exception, or one of its causes, is an AWS error of a receipt handle that is no longer valid: the
     * message was deleted, released or received again (0021). A harmless race, never a failure that will not change.
     */
    public static boolean isReceiptHandleError(Throwable error) {
        return hasCode(error, RECEIPT_HANDLE_CODES);
    }

    /**
     * Like {@link #isReceiptHandleError}, and also the code InvalidParameterValue. Only for the three calls that take a
     * receipt handle: an extension, a release and a delete. There a wrong queue URL gives QueueDoesNotExist and the
     * timeout is a constant, so the handle is the one parameter that can be invalid (0021). Never use it for another call.
     */
    public static boolean isReceiptHandleCallError(Throwable error) {
        return isReceiptHandleError(error) || hasCode(error, Set.of(INVALID_HANDLE_IN_HANDLE_CALL));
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
