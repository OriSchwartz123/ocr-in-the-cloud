package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeEc2;
import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.Instances;
import dsp.ocr.common.MissingCredentialsException;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Storage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Task 3.1: the entry point, on fakes: the argument, the settings and the credentials come before any call (design D7). */
class CleanupTest {
    @TempDir
    Path dir;

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    private final AtomicInteger opened = new AtomicInteger();
    private final List<String> output = new ArrayList<>();
    private final FakeEc2 ec2 = new FakeEc2();
    private final FakeSqs sqs = new FakeSqs();
    private final FakeS3 s3 = new FakeS3();
    private Optional<String> answer = Optional.of("yes");

    private final CleanupRun.Console console = new CleanupRun.Console() {
        @Override
        public void print(String line) {
            output.add(line);
        }

        @Override
        public Optional<String> readLine() {
            return answer;
        }
    };

    private Cleanup.SessionFactory sessions() {
        return settings -> {
            opened.incrementAndGet();
            return new Cleanup.Session() {
                @Override
                public List<CleanupRun.Region> regions() {
                    return List.of(new CleanupRun.Region("us-east-1", new Instances(ec2), new Queues(sqs)));
                }

                @Override
                public Storage storage() {
                    return new Storage(s3);
                }

                @Override
                public void close() {
                }
            };
        };
    }

    private Path settings() throws IOException {
        Path file = dir.resolve("app.properties");
        Files.writeString(file, "aws.region=us-east-1\ns3.bucket=dsp-ocr-me-1a2b\nami.id=ami-0abc\n"
                + "manager.instance.type=t3.small\nworker.instance.type=t3.small\ninstances.global.cap=9\n");
        return file;
    }

    private int run(String[] args, Path settings, Runnable credentials) {
        return Cleanup.run(args, settings, err, credentials, sessions(), console, d -> { });
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void anUnknownArgumentPrintsTheUsageMakesNoCallAndReadsNoSettings() {
        for (String[] args : List.of(new String[] {"--bad"}, new String[] {"yes"}, new String[] {"--yes", "--yes"})) {
            assertEquals(1, run(args, dir.resolve("none.properties"), () -> { }));
        }
        assertTrue(err().contains(Cleanup.USAGE), err());
        assertFalse(err().contains("Settings error"), err());
        assertEquals(0, opened.get());
    }

    @Test
    void noCredentialsPrintTheirMessageAndMakeNoCall() throws IOException {
        int status = run(new String[0], settings(), () -> {
            throw new MissingCredentialsException("no AWS credentials were found for the profile 'default'", null);
        });
        assertEquals(1, status);
        assertTrue(err().contains("no AWS credentials were found"), err());
        assertEquals(0, opened.get());
        assertTrue(ec2.describeRequests.isEmpty());
    }

    @Test
    void aMissingSettingsFileIsAnErrorWithStatusOne() {
        assertEquals(1, run(new String[0], dir.resolve("none.properties"), () -> { }));
        assertTrue(err().contains("Settings error"), err());
        assertEquals(0, opened.get());
    }

    @Test
    void withNoArgumentItAsksAndWithYesArgumentItDoesNot() throws IOException {
        ec2.add("running", java.util.Map.of(Instances.ROLE, "manager"));
        answer = Optional.of("no");
        assertEquals(1, run(new String[0], settings(), () -> { }));
        assertTrue(ec2.terminateRequests.isEmpty());
        answer = Optional.empty();   // would refuse if it asked
        assertEquals(0, run(new String[] {"--yes"}, settings(), () -> { }));
        assertEquals(1, ec2.terminateRequests.size());
        assertEquals(2, opened.get());
    }
}
