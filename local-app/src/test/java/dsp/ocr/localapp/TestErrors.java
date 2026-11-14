package dsp.ocr.localapp;

import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.sqs.model.SqsException;

/** Real SDK exceptions for the tests of the client's failure policy (0020). */
final class TestErrors {
    private TestErrors() {
    }

    static AwsErrorDetails details(String code) {
        return AwsErrorDetails.builder().errorCode(code).errorMessage("test").serviceName("test").build();
    }

    static S3Exception s3Expired() {
        return (S3Exception) S3Exception.builder().message("The provided token has expired.")
                .statusCode(400).awsErrorDetails(details("ExpiredToken")).build();
    }

    static SqsException sqsExpired() {
        return (SqsException) SqsException.builder().message("The provided token has expired.")
                .statusCode(400).awsErrorDetails(details("ExpiredToken")).build();
    }

    /** An S3 failure that a retry may change (a server error), unlike expired or refused credentials. */
    static S3Exception s3Other() {
        return (S3Exception) S3Exception.builder().message("We encountered an internal error. Please try again.")
                .statusCode(500).awsErrorDetails(details("InternalError")).build();
    }

    /** SQS's documented code for a missing permission (the page of common errors of SQS). */
    static SqsException sqsDenied() {
        return (SqsException) SqsException.builder().message("You do not have sufficient access to perform this action.")
                .statusCode(400).awsErrorDetails(details("AccessDeniedException")).build();
    }

    /** S3's documented code for a missing permission. */
    static S3Exception s3Denied() {
        return (S3Exception) S3Exception.builder().message("Access Denied")
                .statusCode(403).awsErrorDetails(details("AccessDenied")).build();
    }

    static SqsException sqsWithCode(String code) {
        return (SqsException) SqsException.builder().message("test").statusCode(400).awsErrorDetails(details(code)).build();
    }

    static S3Exception s3WithCode(String code) {
        return (S3Exception) S3Exception.builder().message("test").statusCode(403).awsErrorDetails(details(code)).build();
    }

    /** An EC2 failure with a code, for the launch and the reads of the tags (ec2-deployment). */
    static software.amazon.awssdk.services.ec2.model.Ec2Exception ec2WithCode(String code) {
        return (software.amazon.awssdk.services.ec2.model.Ec2Exception) software.amazon.awssdk.services.ec2.model.Ec2Exception
                .builder().message("test").statusCode(400).awsErrorDetails(details(code)).build();
    }
}
