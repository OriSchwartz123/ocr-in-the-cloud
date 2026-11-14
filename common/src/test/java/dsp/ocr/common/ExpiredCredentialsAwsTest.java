package dsp.ocr.common;

import java.nio.file.Path;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import software.amazon.awssdk.awscore.exception.AwsServiceException;

/**
 * Task 8.3, design D11: shows the error that SQS and S3 return for expired credentials. Runs only when the environment
 * variable AWS_PROFILE is {@code expired-check}, a profile that the student copied by hand from a session that has
 * since ended. It prints only the exception class, the error code and the HTTP status of each call, never a credential.
 */
@Tag("aws")
@EnabledIfEnvironmentVariable(named = "AWS_PROFILE", matches = "expired-check")
class ExpiredCredentialsAwsTest {
    private static void show(String service, Supplier<?> call) {
        try {
            call.get();
            System.out.println("ExpiredCredentialsAwsTest: " + service + " call succeeded (credentials still valid)");
        } catch (RuntimeException e) {
            String code = e instanceof AwsServiceException a && a.awsErrorDetails() != null
                    ? a.awsErrorDetails().errorCode() : "(none)";
            String status = e instanceof AwsServiceException a ? Integer.toString(a.statusCode()) : "(none)";
            System.out.println("ExpiredCredentialsAwsTest: " + service + " class=" + e.getClass().getName()
                    + " code=" + code + " status=" + status + " isExpiredCredentials=" + AwsErrors.isExpiredCredentials(e));
        }
    }

    @Test
    void printTheErrorOfExpiredCredentials() {
        Settings settings = SettingsLoader.fromFile(Path.of(System.getProperty("settings.file")));
        try (var sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             var s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE)) {
            show("sqs", sqs::listQueues);
            show("s3", s3::listBuckets);
        }
    }
}
