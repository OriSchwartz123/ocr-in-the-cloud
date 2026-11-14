package dsp.ocr.common;

import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Against the real AWS, only with {@code mvnw -Paws-leftovers verify}: fails if a queue, bucket or object of a test run
 * (prefix {@code dsp-ocr-test-}) is left. The logic is in {@link AwsLeftoversCheck}, which is tested locally.
 */
@Tag("aws-leftovers")
class AwsLeftoversTest {
    @Test
    void nothingOfTheTestsIsLeft() throws Exception {
        Settings settings = SettingsLoader.fromFile(Path.of(System.getProperty("settings.file")));
        try (var sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             var s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE)) {
            new AwsLeftoversCheck(sqs, s3, d -> Thread.sleep(d.toMillis())).check();
        }
    }
}
