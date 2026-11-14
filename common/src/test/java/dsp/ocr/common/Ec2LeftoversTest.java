package dsp.ocr.common;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ec2.Ec2Client;

/**
 * Against the real AWS, only with {@code mvnw -Paws-leftovers verify}: fails if an instance of any test run (the tag
 * {@code dsp-ocr:test-run}) is in any state but {@code terminated}, in {@code us-east-1} or in {@code us-west-2} (rule 3 of
 * ec2-deployment). It only reads. The logic is in {@link Ec2TestRun}, which is tested locally.
 */
@Tag("aws-leftovers")
class Ec2LeftoversTest {
    @Test
    void noInstanceOfATestRunIsLeftInEitherRegion() {
        Settings settings = SettingsLoader.fromFile(Path.of(System.getProperty("settings.file")));
        Map<String, Ec2Client> clients = new LinkedHashMap<>();
        try {
            for (String region : Settings.ALLOWED_REGIONS.stream().sorted().toList()) {
                clients.put(region, AwsClients.ec2(new Settings(region, settings.s3Bucket(), settings.amiId(),
                        settings.managerInstanceType(), settings.workerInstanceType(), settings.instancesGlobalCap()),
                        CredentialsSource.CREDENTIALS_FILE));
            }
            Ec2TestRun.checkNoInstanceOfAnyRun(clients);
        } finally {
            clients.values().forEach(Ec2Client::close);
        }
    }
}
