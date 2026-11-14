package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;
import software.amazon.awssdk.services.sqs.model.SqsException;

class AwsErrorsTest {
    private static AwsServiceException withCode(String code) {
        return AwsServiceException.builder().message("error")
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).build();
    }

    @Test
    void expiredTokenIsExpiredCredentials() {
        assertTrue(AwsErrors.isExpiredCredentials(withCode("ExpiredToken")));
    }

    @Test
    void expiredTokenAsACauseIsExpiredCredentials() {
        assertTrue(AwsErrors.isExpiredCredentials(new RuntimeException("wrapper", withCode("ExpiredToken"))));
    }

    @Test
    void expiredTokenAsSqsAndS3ReturnItIsExpiredCredentials() {
        // The real answers, recorded on 2026-11-14: SQS ListQueues gives 403, S3 ListBuckets gives 400.
        AwsErrorDetails details = AwsErrorDetails.builder().errorCode("ExpiredToken").build();
        assertTrue(AwsErrors.isExpiredCredentials(
                SqsException.builder().statusCode(403).message("expired").awsErrorDetails(details).build()));
        assertTrue(AwsErrors.isExpiredCredentials(
                S3Exception.builder().statusCode(400).message("expired").awsErrorDetails(details).build()));
    }

    @Test
    void otherCodesAreNotExpiredCredentials() {
        assertFalse(AwsErrors.isExpiredCredentials(withCode("AccessDenied")));
        assertFalse(AwsErrors.isExpiredCredentials(withCode("InvalidClientTokenId")));
        assertFalse(AwsErrors.isExpiredCredentials(SdkClientException.create("no route to host")));
        assertFalse(AwsErrors.isExpiredCredentials(AwsServiceException.builder().message("no details").build()));
    }

    @Test
    void queueDoesNotExistIsAMissingQueue() {
        assertTrue(AwsErrors.isQueueMissing(QueueDoesNotExistException.builder().message("gone").build()));
        assertTrue(AwsErrors.isQueueMissing(new RuntimeException("wrapper",
                QueueDoesNotExistException.builder().message("gone").build())));
    }

    @Test
    void otherSqsErrorsAreNotAMissingQueue() {
        assertFalse(AwsErrors.isQueueMissing(SqsException.builder().message("other").build()));
        assertFalse(AwsErrors.isQueueMissing(SdkClientException.create("no route to host")));
    }

    @Test
    void documentedAccessCodesArePermanentAccessFailures() {
        for (String code : new String[] {"AccessDenied", "AccessDeniedException", "NotAuthorized",
            "InvalidAccessKeyId", "InvalidClientTokenId", "SignatureDoesNotMatch"}) {
            assertTrue(AwsErrors.isPermanentAccessFailure(withCode(code)), code);
            assertTrue(AwsErrors.isCredentialsOrAccessFailure(withCode(code)), code);
            assertFalse(AwsErrors.isExpiredCredentials(withCode(code)), code);
        }
        assertTrue(AwsErrors.isPermanentAccessFailure(new RuntimeException("wrapper", withCode("AccessDenied"))));
    }

    /** ec2-deployment, task 2.4 (0020, "EC2's code of a missing permission"). */
    @Test
    void ec2UnauthorizedOperationIsAPermanentAccessFailure() {
        assertTrue(AwsErrors.isPermanentAccessFailure(withCode("UnauthorizedOperation")));
        assertTrue(AwsErrors.isCredentialsOrAccessFailure(withCode("UnauthorizedOperation")));
        assertFalse(AwsErrors.isExpiredCredentials(withCode("UnauthorizedOperation")));
    }

    @Test
    void noEc2CodeIsAMissingQueueOrAReceiptHandleError() {
        for (String code : new String[] {"UnauthorizedOperation", "InstanceLimitExceeded", "InsufficientInstanceCapacity",
            "RequestLimitExceeded", "InvalidInstanceID.NotFound", "InvalidAMIID.NotFound"}) {
            assertFalse(AwsErrors.isQueueMissing(withCode(code)), code);
            assertFalse(AwsErrors.isReceiptHandleError(withCode(code)), code);
            assertFalse(AwsErrors.isReceiptHandleCallError(withCode(code)), code);
        }
        // Only a missing permission stops a component; a limit or a throttle may pass (0003, 0022).
        for (String code : new String[] {"InstanceLimitExceeded", "InsufficientInstanceCapacity", "RequestLimitExceeded"}) {
            assertFalse(AwsErrors.isCredentialsOrAccessFailure(withCode(code)), code);
        }
    }

    @Test
    void expiredCredentialsAreBothButAnythingElseIsNeither() {
        assertTrue(AwsErrors.isCredentialsOrAccessFailure(withCode("ExpiredToken")));
        assertFalse(AwsErrors.isPermanentAccessFailure(withCode("ExpiredToken")));
        // Malformed or wrongly formed requests and tokens are not permissions (0020).
        for (String code : new String[] {"InternalError", "ThrottlingException", "ServiceUnavailable", "SlowDown",
            "InvalidToken", "InvalidSecurity", "IncompleteSignature"}) {
            assertFalse(AwsErrors.isCredentialsOrAccessFailure(withCode(code)), code);
        }
        assertFalse(AwsErrors.isCredentialsOrAccessFailure(SdkClientException.create("no route to host")));
        assertFalse(AwsErrors.isCredentialsOrAccessFailure(withNoDetails()));
    }

    private static AwsServiceException withNoDetails() {
        return AwsServiceException.builder().message("no details").build();
    }

    // ---- receipt handle errors (worker-loop, 3.5)

    @Test
    void theTwoDocumentedCodesAreReceiptHandleErrors() {
        for (String code : new String[] {"ReceiptHandleIsInvalid", "MessageNotInflight"}) {
            assertTrue(AwsErrors.isReceiptHandleError(withCode(code)), code);
            assertTrue(AwsErrors.isReceiptHandleError(new RuntimeException("wrapper", withCode(code))), code);
            assertFalse(AwsErrors.isQueueMissing(withCode(code)), code);
            assertFalse(AwsErrors.isCredentialsOrAccessFailure(withCode(code)), code);
        }
    }

    @Test
    void invalidParameterValueIsAHandleErrorOnlyForTheCallsThatTakeAHandle() {
        AwsServiceException error = withCode("InvalidParameterValue");
        assertTrue(AwsErrors.isReceiptHandleCallError(error));
        assertTrue(AwsErrors.isReceiptHandleCallError(new RuntimeException("wrapper", error)));
        assertTrue(AwsErrors.isReceiptHandleCallError(withCode("ReceiptHandleIsInvalid")));
        assertFalse(AwsErrors.isReceiptHandleError(error));
        assertFalse(AwsErrors.isQueueMissing(error));
        assertFalse(AwsErrors.isCredentialsOrAccessFailure(error));
        assertFalse(AwsErrors.isReceiptHandleCallError(withCode("ExpiredToken")));
        assertFalse(AwsErrors.isReceiptHandleCallError(SdkClientException.create("no route to host")));
    }

    @Test
    void otherErrorsAreNotReceiptHandleErrors() {
        for (String code : new String[] {"ExpiredToken", "AccessDenied", "QueueDoesNotExist"}) {
            assertFalse(AwsErrors.isReceiptHandleError(withCode(code)), code);
        }
        assertFalse(AwsErrors.isReceiptHandleError(QueueDoesNotExistException.builder().message("gone").build()));
        assertFalse(AwsErrors.isReceiptHandleError(SdkClientException.create("no route to host")));
    }
}
