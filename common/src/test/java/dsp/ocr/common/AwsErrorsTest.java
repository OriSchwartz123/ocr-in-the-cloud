package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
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
}
