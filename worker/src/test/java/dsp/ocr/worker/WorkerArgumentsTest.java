package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.SettingsException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class WorkerArgumentsTest {
    static final String WORKER_QUEUE = "queue.worker=https://sqs.us-east-1.amazonaws.com/123456789012/q-w";
    static final String RESULTS_QUEUE = "queue.results=https://sqs.us-east-1.amazonaws.com/123456789012/q-r";
    static final String MANAGER_INSTANCE = "manager.instance=i-0abc123def4567890";

    /** The six settings only. */
    static String[] settingsOnly(String... extra) {
        List<String> args = new ArrayList<>(List.of("aws.region=us-east-1", "s3.bucket=b", "ami.id=ami-1",
                "manager.instance.type=t3.small", "worker.instance.type=t3.medium", "instances.global.cap=9"));
        args.addAll(List.of(extra));
        return args.toArray(new String[0]);
    }

    /** The six settings, the two queue URLs (worker-loop), the manager's instance (0008), and the given arguments. */
    static String[] with(String... extra) {
        List<String> args = new ArrayList<>(List.of(WORKER_QUEUE, RESULTS_QUEUE, MANAGER_INSTANCE));
        args.addAll(List.of(extra));
        return settingsOnly(args.toArray(new String[0]));
    }

    private static String errorOf(String... extra) {
        return assertThrows(SettingsException.class, () -> WorkerArguments.parse(with(extra))).getMessage();
    }

    @Test
    void theManagersOwnNArgumentsAreRejectedByName() {
        assertTrue(errorOf("ocr.tessdata=/a", "manager.clients.n=1").contains("manager.clients.n"));
        assertTrue(errorOf("ocr.tessdata=/a", "worker.files.n=1").contains("worker.files.n"));
    }

    @Test
    void forwardSlashPathIsAccepted() {
        WorkerArguments a = WorkerArguments.parse(with("ocr.tessdata=C:/dev/dsp-ass1/tessdata"));
        assertEquals(Path.of("C:/dev/dsp-ass1/tessdata"), a.tessdata());
        assertEquals("us-east-1", a.settings().awsRegion());
    }

    @Test
    void backslashPathIsAccepted() {
        WorkerArguments a = WorkerArguments.parse(with("ocr.tessdata=C:\\dev\\dsp-ass1\\tessdata"));
        assertEquals("C:\\dev\\dsp-ass1\\tessdata", a.tessdata().toString().replace('/', '\\'));
    }

    @Test
    void valueWithASpaceIsRejected() {
        assertTrue(errorOf("ocr.tessdata=C:\\My Files\\tessdata").contains("ocr.tessdata"));
    }

    @Test
    void emptyValueIsRejected() {
        assertTrue(errorOf("ocr.tessdata=").contains("ocr.tessdata"));
    }

    @Test
    void missingArgumentIsRejected() {
        assertTrue(errorOf().contains("ocr.tessdata"));
    }

    @Test
    void secondArgumentIsRejected() {
        assertTrue(errorOf("ocr.tessdata=/a", "ocr.tessdata=/b").contains("ocr.tessdata"));
    }

    @Test
    void otherUnknownKeysAreStillRejectedByName() {
        assertTrue(errorOf("ocr.tessdata=/a", "bogus.key=1").contains("bogus.key"));
    }

    // ---- credentials, queue.worker and queue.results (worker-loop, 4.1)

    private static String errorOfExactly(String... all) {
        return assertThrows(SettingsException.class, () -> WorkerArguments.parse(all)).getMessage();
    }

    @Test
    void noCredentialsArgumentGivesTheInstanceProfile() {
        assertEquals(CredentialsSource.INSTANCE_PROFILE, WorkerArguments.parse(with("ocr.tessdata=/a")).credentials());
        assertEquals(CredentialsSource.INSTANCE_PROFILE,
                WorkerArguments.parse(with("ocr.tessdata=/a", "credentials=instance")).credentials());
    }

    @Test
    void credentialsProfileGivesTheFile() {
        assertEquals(CredentialsSource.CREDENTIALS_FILE,
                WorkerArguments.parse(with("ocr.tessdata=/a", "credentials=profile")).credentials());
    }

    @Test
    void anotherCredentialsValueFailsAndNamesTheArgumentButNotTheValue() {
        String message = errorOf("ocr.tessdata=/a", "credentials=env-SECRETLOOKING");
        assertTrue(message.contains("credentials"), message);
        assertTrue(message.contains("instance") && message.contains("profile"), message);
        assertFalse(message.contains("SECRETLOOKING"), message);
    }

    @Test
    void aSecondCredentialsArgumentFailsAndNamesIt() {
        assertTrue(errorOf("ocr.tessdata=/a", "credentials=profile", "credentials=instance").contains("credentials"));
    }

    @Test
    void theQueueUrlsAreKept() {
        WorkerArguments a = WorkerArguments.parse(with("ocr.tessdata=/a"));
        assertEquals("https://sqs.us-east-1.amazonaws.com/123456789012/q-w", a.workerQueueUrl());
        assertEquals("https://sqs.us-east-1.amazonaws.com/123456789012/q-r", a.resultsQueueUrl());
    }

    @Test
    void aMissingQueueResultsFailsAndNamesIt() {
        String message = errorOfExactly(settingsOnly("ocr.tessdata=/a", WORKER_QUEUE));
        assertTrue(message.contains("queue.results"), message);
    }

    @Test
    void aMissingQueueWorkerFailsAndNamesIt() {
        assertTrue(errorOfExactly(settingsOnly("ocr.tessdata=/a", RESULTS_QUEUE)).contains("queue.worker"));
    }

    @Test
    void aQueueUrlWithAnUnderscoreInTheNameIsAccepted() {
        WorkerArguments a = WorkerArguments.parse(settingsOnly("ocr.tessdata=/a", RESULTS_QUEUE, MANAGER_INSTANCE,
                "queue.worker=https://sqs.us-east-1.amazonaws.com/123456789012/dsp-ocr-test_1-worker"));
        assertTrue(a.workerQueueUrl().endsWith("dsp-ocr-test_1-worker"));
    }

    @Test
    void aQueueUrlWithASpaceFailsAndNamesTheArgument() {
        assertTrue(errorOfExactly(settingsOnly("ocr.tessdata=/a", RESULTS_QUEUE, "queue.worker=https://x/a b"))
                .contains("queue.worker"));
    }

    @Test
    void aSecondQueueArgumentFails() {
        assertTrue(errorOf("ocr.tessdata=/a", WORKER_QUEUE).contains("queue.worker"));
    }

    @Test
    void theSettingsFileStillRejectsQueueWorkerAsUnknown() {
        java.util.Map<String, String> values = new java.util.LinkedHashMap<>(dsp.ocr.common.Settings.fromMap(
                java.util.Map.of("aws.region", "us-east-1", "s3.bucket", "b", "ami.id", "a", "manager.instance.type", "m",
                        "worker.instance.type", "w", "instances.global.cap", "9")).toMap());
        values.put("queue.worker", "https://x/q");
        String message = assertThrows(SettingsException.class, () -> dsp.ocr.common.Settings.fromMap(values)).getMessage();
        assertTrue(message.contains("queue.worker"), message);
    }

    // ---- manager.instance and environment (scaling-and-lifecycle 3.1; 0008, 0022)

    @Test
    void theManagersInstanceIsKeptAndTheDefaultIsEc2() {
        WorkerArguments a = WorkerArguments.parse(with("ocr.tessdata=/a"));
        assertEquals("i-0abc123def4567890", a.managerInstance());
        assertEquals(WorkerArguments.Location.EC2, a.location());
    }

    @Test
    void aMissingManagerInstanceOnEc2FailsAndNamesIt() {
        String message = errorOfExactly(settingsOnly("ocr.tessdata=/a", WORKER_QUEUE, RESULTS_QUEUE));
        assertTrue(message.contains("manager.instance"), message);
        assertTrue(errorOfExactly(settingsOnly("ocr.tessdata=/a", WORKER_QUEUE, RESULTS_QUEUE, "environment=ec2"))
                .contains("manager.instance"));
    }

    @Test
    void aLocalWorkerNeedsNoManagerInstance() {
        WorkerArguments a = WorkerArguments.parse(settingsOnly("ocr.tessdata=/a", WORKER_QUEUE, RESULTS_QUEUE, "environment=local"));
        assertEquals(WorkerArguments.Location.LOCAL, a.location());
        assertEquals(null, a.managerInstance());
    }

    @Test
    void anotherEnvironmentValueFailsAndNamesTheArgumentAndTheTwoValuesButNotTheValue() {
        String message = errorOf("ocr.tessdata=/a", "environment=cloud-SECRETLOOKING");
        assertTrue(message.contains("environment") && message.contains("ec2") && message.contains("local"), message);
        assertFalse(message.contains("SECRETLOOKING"), message);
    }

    @Test
    void aSecondEnvironmentOrManagerInstanceFails() {
        assertTrue(errorOf("ocr.tessdata=/a", "environment=local", "environment=ec2").contains("environment"));
        assertTrue(errorOf("ocr.tessdata=/a", "manager.instance=i-0bbb").contains("manager.instance"));
    }

    @Test
    void aManagerInstanceWithAnUnsafeCharacterFailsAndNamesTheArgument() {
        assertTrue(errorOfExactly(settingsOnly("ocr.tessdata=/a", WORKER_QUEUE, RESULTS_QUEUE, "manager.instance=i 0abc"))
                .contains("manager.instance"));
        assertTrue(errorOfExactly(settingsOnly("ocr.tessdata=/a", WORKER_QUEUE, RESULTS_QUEUE, "manager.instance="))
                .contains("manager.instance"));
    }

    @Test
    void theInstanceTypeSettingIsNotTakenForTheManagerInstanceArgument() {
        // "manager.instance.type" is one of the six settings and starts with the same letters as "manager.instance".
        WorkerArguments a = WorkerArguments.parse(with("ocr.tessdata=/a"));
        assertEquals("t3.small", a.settings().managerInstanceType());
    }

    @Test
    void theSettingsFileRejectsManagerInstanceAsUnknown() {
        java.util.Map<String, String> values = new java.util.LinkedHashMap<>(dsp.ocr.common.Settings.fromMap(
                java.util.Map.of("aws.region", "us-east-1", "s3.bucket", "b", "ami.id", "a", "manager.instance.type", "m",
                        "worker.instance.type", "w", "instances.global.cap", "9")).toMap());
        values.put("manager.instance", "i-0abc");
        String message = assertThrows(SettingsException.class, () -> dsp.ocr.common.Settings.fromMap(values)).getMessage();
        assertTrue(message.contains("manager.instance"), message);
    }
}