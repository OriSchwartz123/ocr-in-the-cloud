package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.MissingCredentialsException;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Storage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalApplicationTest {
    @TempDir
    Path dir;

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    private String input() throws IOException {
        Path file = dir.resolve("input.txt");
        Files.writeString(file, "http://x/y.png\n");
        return file.toString();
    }

    private Path settingsWithCap(String cap) throws IOException {
        Path file = dir.resolve("app.properties");
        Files.writeString(file, "aws.region=us-east-1\ns3.bucket=b\nami.id=ami-1\n"
                + "manager.instance.type=t3.small\nworker.instance.type=t3.medium\ninstances.global.cap=" + cap + "\n");
        return file;
    }

    @Test
    void badArgumentsPrintUsageEvenWithoutSettingsFile() throws IOException {
        int status = LocalApplication.run(new String[] {input(), "out.html", "2"}, dir.resolve("none.properties"), err);
        assertEquals(1, status);
        assertTrue(err().contains(LocalAppArguments.USAGE), err());
        assertTrue(!err().contains("Settings error"), err());
    }

    @Test
    void noArgumentsPrintUsage() {
        assertEquals(1, LocalApplication.run(new String[0], dir.resolve("none.properties"), err));
        assertTrue(err().contains(LocalAppArguments.USAGE), err());
    }

    @Test
    void capOf25Fails() throws IOException {
        int status = LocalApplication.run(new String[] {input(), "out.html", "2", "5"}, settingsWithCap("25"), err);
        assertEquals(1, status);
        assertTrue(err().contains("instances.global.cap"), err());
    }

    @Test
    void missingSettingsFileSaysToCopyTheExample() throws IOException {
        int status = LocalApplication.run(new String[] {input(), "out.html", "2", "5"}, dir.resolve("none.properties"), err);
        assertEquals(1, status);
        assertTrue(err().contains("app.properties.example"), err());
    }

    @Test
    void anInputFileWithNoLinksFailsBeforeTheSettingsAreLoadedAndMakesNoCallToAws() throws IOException {
        Path empty = Files.write(dir.resolve("empty.txt"), new byte[0]);
        Runnable failing = () -> {
            throw new AssertionError("the credentials must not be checked");
        };

        int status = runWith(new String[] {empty.toString(), "out.html", "2", "5"}, dir.resolve("none.properties"), failing, NEVER);

        assertEquals(1, status);
        assertTrue(err().contains("no links") && err().contains("empty.txt"), err());
        assertTrue(err().contains(LocalAppArguments.USAGE), err());
        assertTrue(!err().contains("Settings error"), err());
    }

    @Test
    void outputFileMistakesFailBeforeTheSettingsAreLoaded() throws IOException {
        Path noSettings = dir.resolve("none.properties");
        String in = input();
        Path folder = Files.createDirectory(dir.resolve("samples"));
        String[][] cases = {
            {in, "missing-folder/out.html", "2", "5", "missing-folder"},
            {in, "", "2", "5", "outputFileName"},
            {in, dir.resolve(".").resolve("input.txt").toString(), "2", "5", "input.txt"},
            {in, folder.toString(), "2", "5", "samples"},
        };
        for (String[] c : cases) {
            errBytes.reset();
            int status = LocalApplication.run(new String[] {c[0], c[1], c[2], c[3]}, noSettings, err);
            assertEquals(1, status, c[1]);
            assertTrue(err().contains(c[4]), err());
            assertTrue(err().contains(LocalAppArguments.USAGE), err());
            assertTrue(!err().contains("Settings error"), err());
        }
    }

    // ---- client-aws-wiring, 9.1: the overload that is given the credentials check and the AWS session

    private static final LocalApplication.SessionFactory NEVER = settings -> {
        throw new AssertionError("the AWS session must not be opened");
    };

    private int runWith(String[] args, Path settingsFile, Runnable credentialsCheck, LocalApplication.SessionFactory sessions) {
        return LocalApplication.run(args, settingsFile, err, credentialsCheck, sessions, duration -> { }, RunLog.SLF4J);
    }

    private static LocalApplication.AwsSession session(FakeSqs sqs, FakeS3 s3) {
        ClientAws aws = new ClientAws(new Queues(sqs), new Storage(s3), QueueNames.SYSTEM, FakeManager.BUCKET, "us-east-1");
        return new LocalApplication.AwsSession() {
            @Override
            public ClientAws aws() {
                return aws;
            }

            @Override
            public ClientEc2 ec2() {
                return TestEc2.neverLaunching(s3, FakeManager.BUCKET);
            }

            @Override
            public void close() {
            }
        };
    }

    @Test
    void argumentAndSettingsErrorsMakeNoCallToAwsAndDoNotCheckCredentials() throws IOException {
        Runnable failing = () -> {
            throw new AssertionError("the credentials must not be checked");
        };
        assertEquals(1, runWith(new String[] {input(), "out.html", "2"}, dir.resolve("none.properties"), failing, NEVER));
        assertEquals(1, runWith(new String[] {input(), "out.html", "2", "5"}, settingsWithCap("25"), failing, NEVER));
    }

    @Test
    void noCredentialsForTheProfileStopsBeforeAnyCallEvenWithTerminate() throws IOException {
        Runnable check = () -> {
            throw new MissingCredentialsException("no AWS credentials were found in the credentials file for the "
                    + "profile 'my-profile'; copy them from AWS Details", new RuntimeException());
        };
        int status = runWith(new String[] {input(), "out.html", "2", "5", "terminate"}, settingsWithCap("9"), check, NEVER);
        assertEquals(1, status);
        assertTrue(err().contains("profile 'my-profile'"), err());
        assertTrue(err().contains("AWS Details"), err());
    }

    @Test
    void validInputRunsAWholeTaskOnTheFakesAndReturnsZero() throws IOException {
        FakeSqs sqs = new FakeSqs();
        FakeS3 s3 = new FakeS3();
        FakeManager manager = new FakeManager(sqs, s3).install();
        Path out = dir.resolve("out.html");
        int status = runWith(new String[] {input(), out.toString(), "2", "5"}, settingsWithCap("9"), () -> { },
                settings -> session(sqs, s3));
        assertEquals(0, status);
        assertEquals("", err());
        assertTrue(Files.readString(out, StandardCharsets.UTF_8).contains("<img src=\"http://x/1.png\">"));
        assertEquals(List.of(), sqs.queueUrls().stream().filter(u -> u.contains("response")).toList());
        assertNotNull(manager.newTask);
    }

    @Test
    void twoRunsGetDifferentTaskIds() throws IOException {
        Set<UUID> ids = new HashSet<>();
        for (int i = 0; i < 2; i++) {
            FakeSqs sqs = new FakeSqs();
            FakeS3 s3 = new FakeS3();
            FakeManager manager = new FakeManager(sqs, s3).install();
            assertEquals(0, runWith(new String[] {input(), dir.resolve("out" + i + ".html").toString(), "2", "5"},
                    settingsWithCap("9"), () -> { }, settings -> session(sqs, s3)));
            ids.add(manager.newTask.taskId());
        }
        assertEquals(2, ids.size());
    }
}
