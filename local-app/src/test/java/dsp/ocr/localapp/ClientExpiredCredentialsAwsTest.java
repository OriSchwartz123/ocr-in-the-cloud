package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsLoader;
import dsp.ocr.common.Storage;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/**
 * Design D8, proposal P2: the client's whole answer to expired credentials, against the real AWS. Runs only when the
 * environment variable AWS_PROFILE is {@code expired-check}, a profile copied by hand from a session that has since
 * ended. With valid credentials it would create a bucket and queues, so it must never run with them. It uses names of
 * its own with the prefix of the tests; with expired credentials nothing can be created.
 */
@Tag("aws")
@EnabledIfEnvironmentVariable(named = "AWS_PROFILE", matches = "expired-check")
class ClientExpiredCredentialsAwsTest {
    @TempDir
    Path dir;

    @Test
    void theClientStopsAtTheFirstStepAndSaysThatTerminateWasNotSent() throws Exception {
        Settings settings = SettingsLoader.fromFile(Path.of(System.getProperty("settings.file")));
        String prefix = "dsp-ocr-test-expired" + UUID.randomUUID().toString().substring(0, 8);
        Path input = dir.resolve("input.txt");
        Files.writeString(input, "http://x/1.png\n");
        LocalAppArguments args = LocalAppArguments.parse(
                new String[] {input.toString(), dir.resolve("out.html").toString(), "2", "5", "terminate"});
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
        int status;
        try (var sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
             var s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE)) {
            ClientAws aws = new ClientAws(new Queues(sqs), new Storage(s3), new QueueNames(prefix), prefix,
                    settings.awsRegion());
            status = new TaskRun(args, aws, TestEc2.neverLaunching(new dsp.ocr.common.FakeS3(), prefix), UUID.randomUUID(), Sleeper.THREAD, err, RunLog.SLF4J).run();
        }
        String message = errBytes.toString(StandardCharsets.UTF_8);
        System.out.println("ClientExpiredCredentialsAwsTest: status=" + status + System.lineSeparator() + message);
        assertEquals(1, status);
        assertTrue(message.contains("the AWS credentials have expired (creating the bucket)"), message);
        assertTrue(message.contains("terminate was not sent."), message);
        assertTrue(message.contains("Nothing was left in AWS."), message);
    }
}
