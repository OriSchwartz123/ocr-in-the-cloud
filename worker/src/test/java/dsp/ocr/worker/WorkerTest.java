package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.MissingCredentialsException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The startup of Worker.run (design D2, task 4.2 of worker-loop): the order of the steps, and where each failure stops. */
class WorkerTest {
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    @TempDir
    Path folder;

    private String errText() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void noArgumentsFailsAndNamesAMissingKey() {
        assertEquals(1, Worker.run(new String[0], err));
        assertTrue(errText().contains("aws.region"));
    }

    @Test
    void withoutOcrTessdataFailsAndNamesIt() {
        assertEquals(1, Worker.run(WorkerArgumentsTest.with(), err));
        assertTrue(errText().contains("ocr.tessdata"));
    }

    @Test
    void emptyFolderFailsAndNamesTheFileAndTheFolder() {
        assertEquals(1, Worker.run(WorkerArgumentsTest.with("ocr.tessdata=" + folder), err));
        assertTrue(errText().contains("eng.traineddata"), errText());
        assertTrue(errText().contains(folder.toString()), errText());
    }

    @Test
    void aSettingsErrorMakesNoCredentialsCheckAndNoClient() throws IOException {
        TestEnvironment env = new TestEnvironment(folder);

        assertEquals(1, Worker.run(new String[] {"bogus.key=1"}, env.err, env.environment()));

        assertEquals(0, env.credentialChecks.get());
        assertEquals(0, env.clientsCreated.get());
        assertEquals(0, env.enginesCreated.get());
    }

    @Test
    void aMissingLanguageDataMakesNoCredentialsCheck() throws IOException {
        Path emptyFolder = java.nio.file.Files.createTempDirectory(folder, "empty");
        TestEnvironment env = new TestEnvironment(folder);
        String[] arguments = WorkerArgumentsTest.with("ocr.tessdata=" + emptyFolder.toString().replace('\\', '/'));

        assertEquals(1, Worker.run(arguments, env.err, env.environment()));

        assertEquals(0, env.credentialChecks.get());
        assertEquals(0, env.clientsCreated.get());
        assertTrue(env.errText().contains("eng.traineddata"), env.errText());
    }

    @Test
    void aFailedCredentialsCheckInitializesNoEngineMakesNoCallAndPrintsTheSource() throws IOException {
        TestEnvironment env = new TestEnvironment(folder);
        env.credentialsCheck = source -> {
            throw new MissingCredentialsException("no AWS credentials were found in the credentials file for the profile "
                    + "'default'", null);
        };

        int status = Worker.run(env.arguments("credentials=profile"), env.err, env.environment());

        assertEquals(1, status);
        assertTrue(env.errText().contains("credentials file"), env.errText());
        assertTrue(env.errText().contains("'default'"), env.errText());
        assertEquals(0, env.enginesCreated.get());
        assertEquals(0, env.clientsCreated.get());
        assertEquals(0, env.sqs.receiveRequests.size());
        assertEquals(0, env.callLog.calls.size());
    }

    @Test
    void aFailedCheckOfTheInstanceProfileNamesTheInstanceProfile() throws IOException {
        TestEnvironment env = new TestEnvironment(folder);
        env.credentialsCheck = source -> {
            throw new MissingCredentialsException("no AWS credentials were found for the instance profile "
                    + "LabInstanceProfile", null);
        };

        assertEquals(1, Worker.run(env.arguments(), env.err, env.environment()));

        assertTrue(env.errText().contains("instance profile"), env.errText());
        assertTrue(env.errText().contains("LabInstanceProfile"), env.errText());
    }

    @Test
    void theCredentialsAreCheckedOnceForTheChosenSource() throws IOException {
        TestEnvironment env = new TestEnvironment(folder);
        java.util.List<dsp.ocr.common.CredentialsSource> sources = new java.util.concurrent.CopyOnWriteArrayList<>();
        env.credentialsCheck = sources::add;

        TestEnvironment.Running running = env.new Running("credentials=profile");
        TestEnvironment.waitUntil(() -> env.sqs.receiveRequests.size() > 0);
        assertEquals(1, running.endByDeletingTheWorkerQueue());

        assertEquals(java.util.List.of(dsp.ocr.common.CredentialsSource.CREDENTIALS_FILE), sources);
    }

    @Test
    void anEngineThatFailsToInitializeStopsTheStartupBeforeAnyReceiveAndClosesTheOthers() throws IOException {
        TestEnvironment env = new TestEnvironment(folder);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        env.engineFactory = tessdata -> {
            if (calls.incrementAndGet() == 2) {
                throw new IllegalStateException("cannot initialize the OCR engine");
            }
            FakeEngine engine = new FakeEngine("TEXT");
            env.engines.add(engine);
            return engine;
        };

        assertEquals(1, Worker.run(env.arguments(), env.err, env.environment()));

        assertTrue(env.errText().contains("cannot initialize the OCR engine"), env.errText());
        assertEquals(0, env.sqs.receiveRequests.size());
        assertEquals(1, env.engines.size());
        assertTrue(env.engines.get(0).closed.get());
    }

    @Test
    void twoEnginesAreInitializedBeforeTheFirstReceive() throws IOException {
        TestEnvironment env = new TestEnvironment(folder);
        java.util.concurrent.atomic.AtomicInteger enginesAtFirstReceive = new java.util.concurrent.atomic.AtomicInteger(-1);
        env.sqs.beforeReceive(request -> enginesAtFirstReceive.compareAndSet(-1, env.enginesCreated.get()));

        TestEnvironment.Running running = env.new Running();
        TestEnvironment.waitUntil(() -> enginesAtFirstReceive.get() >= 0);
        running.endByDeletingTheWorkerQueue();

        assertEquals(2, enginesAtFirstReceive.get());
        assertFalse(env.errText().contains("error"), env.errText());
    }
}
