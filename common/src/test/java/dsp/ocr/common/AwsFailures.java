package dsp.ocr.common;

import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;

/** The exceptions that the tests make the fakes throw. */
public final class AwsFailures {
    private AwsFailures() {
    }

    public static AwsServiceException withCode(String code) {
        return AwsServiceException.builder().message("error " + code)
                .awsErrorDetails(AwsErrorDetails.builder().errorCode(code).build()).build();
    }

    public static SdkClientException network() {
        return SdkClientException.create("Unable to execute HTTP request: network down");
    }
}
