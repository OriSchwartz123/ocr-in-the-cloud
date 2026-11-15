package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.SettingsException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The manager's arguments (manager-core, task 4.1; 0004, 0009). */
class ManagerArgumentsTest {
    /** The six settings, the two n arguments, and the given extra arguments. */
    static String[] with(String... extra) {
        List<String> args = new ArrayList<>(List.of("aws.region=us-east-1", "s3.bucket=b", "ami.id=ami-1",
                "manager.instance.type=t3.small", "worker.instance.type=t3.medium", "instances.global.cap=9",
                "manager.clients.n=2", "worker.files.n=5"));
        args.addAll(List.of(extra));
        return args.toArray(new String[0]);
    }

    /** The six settings only, plus the given arguments. */
    static String[] settingsAnd(String... extra) {
        List<String> args = new ArrayList<>(List.of("aws.region=us-east-1", "s3.bucket=b", "ami.id=ami-1",
                "manager.instance.type=t3.small", "worker.instance.type=t3.medium", "instances.global.cap=9"));
        args.addAll(List.of(extra));
        return args.toArray(new String[0]);
    }

    private static String errorOf(String... args) {
        return assertThrows(SettingsException.class, () -> ManagerArguments.parse(args)).getMessage();
    }

    @Test
    void bothNArgumentsAreKept() {
        ManagerArguments arguments = ManagerArguments.parse(with());
        assertEquals(2, arguments.managerClientsN());
        assertEquals(5, arguments.workerFilesN());
        assertEquals("us-east-1", arguments.settings().awsRegion());
    }

    @Test
    void noCredentialsArgumentGivesTheInstanceProfile() {
        assertEquals(CredentialsSource.INSTANCE_PROFILE, ManagerArguments.parse(with()).credentials());
        assertEquals(CredentialsSource.INSTANCE_PROFILE, ManagerArguments.parse(with("credentials=instance")).credentials());
    }

    @Test
    void credentialsProfileGivesTheFile() {
        assertEquals(CredentialsSource.CREDENTIALS_FILE, ManagerArguments.parse(with("credentials=profile")).credentials());
    }

    @Test
    void anotherCredentialsValueFailsAndNamesTheArgumentButNotTheValue() {
        String message = errorOf(with("credentials=env-SECRETLOOKING"));
        assertTrue(message.contains("credentials"), message);
        assertTrue(message.contains("instance") && message.contains("profile"), message);
        assertFalse(message.contains("SECRETLOOKING"), message);
    }

    @Test
    void aSecondCredentialsArgumentFailsAndNamesIt() {
        assertTrue(errorOf(with("credentials=profile", "credentials=instance")).contains("credentials"));
    }

    @Test
    void aMissingManagerClientsNFailsAndNamesIt() {
        assertTrue(errorOf(settingsAnd("worker.files.n=5")).contains("manager.clients.n"));
    }

    @Test
    void aMissingWorkerFilesNFailsAndNamesIt() {
        assertTrue(errorOf(settingsAnd("manager.clients.n=2")).contains("worker.files.n"));
    }

    @Test
    void zeroAndNotANumberAreRejectedByName() {
        assertTrue(errorOf(settingsAnd("manager.clients.n=2", "worker.files.n=0")).contains("worker.files.n"));
        assertTrue(errorOf(settingsAnd("manager.clients.n=2", "worker.files.n=x")).contains("worker.files.n"));
        assertTrue(errorOf(settingsAnd("manager.clients.n=-1", "worker.files.n=5")).contains("manager.clients.n"));
        assertTrue(errorOf(settingsAnd("manager.clients.n=", "worker.files.n=5")).contains("manager.clients.n"));
        assertTrue(errorOf(settingsAnd("manager.clients.n=99999999999", "worker.files.n=5")).contains("manager.clients.n"));
    }

    @Test
    void aSecondNArgumentFailsAndNamesIt() {
        assertTrue(errorOf(with("worker.files.n=7")).contains("worker.files.n"));
    }

    @Test
    void theWorkersOwnArgumentIsRejectedByName() {
        assertTrue(errorOf(with("ocr.tessdata=/opt/tessdata")).contains("ocr.tessdata"));
        assertTrue(errorOf(with("queue.worker=https://q")).contains("queue.worker"));
    }

    // ---- ec2-deployment, task 4.1 (0022, "The manager on a local computer"): the argument environment

    @Test
    void noEnvironmentArgumentGivesEc2() {
        assertEquals(ManagerArguments.Location.EC2, ManagerArguments.parse(with()).location());
        assertEquals(ManagerArguments.Location.EC2, ManagerArguments.parse(with("environment=ec2")).location());
    }

    @Test
    void environmentLocalGivesALocalRun() {
        assertEquals(ManagerArguments.Location.LOCAL, ManagerArguments.parse(with("environment=local")).location());
    }

    @Test
    void anotherEnvironmentValueFailsAndNamesTheArgumentAndTheTwoValues() {
        String message = errorOf(with("environment=cloud"));
        assertTrue(message.contains("environment"), message);
        assertTrue(message.contains("ec2") && message.contains("local"), message);
    }

    @Test
    void theWorkersManagerInstanceArgumentIsRejectedByName() {
        // scaling-and-lifecycle 3.1: manager.instance is only the worker's; "manager.instance.type" is a setting.
        String message = errorOf(with("manager.instance=i-0abc123"));
        assertTrue(message.contains("manager.instance"), message);
        assertEquals("t3.small", ManagerArguments.parse(with()).settings().managerInstanceType());
    }

    @Test
    void aSecondEnvironmentArgumentFailsAndNamesIt() {
        assertTrue(errorOf(with("environment=local", "environment=ec2")).contains("environment"));
    }

    @Test
    void anEmptyEnvironmentFailsAndNamesIt() {
        assertTrue(errorOf(with("environment=")).contains("environment"));
    }

    @Test
    void environmentDoesNotChangeTheCredentialsSource() {
        ManagerArguments local = ManagerArguments.parse(with("environment=local"));
        assertEquals(CredentialsSource.INSTANCE_PROFILE, local.credentials());
        ManagerArguments ec2 = ManagerArguments.parse(with("environment=ec2", "credentials=profile"));
        assertEquals(CredentialsSource.CREDENTIALS_FILE, ec2.credentials());
    }

    @Test
    void aMissingSettingIsStillReportedByName() {
        assertTrue(errorOf("manager.clients.n=2", "worker.files.n=5").contains("aws.region"));
    }
}
