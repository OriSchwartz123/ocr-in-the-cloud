package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.ec2.model.Ec2Exception;
import software.amazon.awssdk.services.ec2.model.RunInstancesRequest;
import software.amazon.awssdk.services.ec2.model.ShutdownBehavior;
import software.amazon.awssdk.services.ec2.model.Tag;

/** Task 2.6 (design D2; 0003, 0008, 0009, 0024): every launch counts, checks the cap, and builds one request. */
class LauncherTest {
    private static Settings settings(String workerType, int cap) {
        return new Settings("us-east-1", "bucket", "ami-0abc", "t3.small", workerType, cap);
    }

    private static Launcher launcher(FakeEc2 ec2, Settings settings) {
        return new Launcher(ec2, new Instances(ec2), settings, Map.of());
    }

    private static void fill(FakeEc2 ec2, int running) {
        for (int i = 0; i < running; i++) {
            ec2.add("running", Map.of(Instances.ROLE, "worker"));
        }
    }

    private static Map<String, String> tagsOf(RunInstancesRequest request) {
        return request.tagSpecifications().get(0).tags().stream().collect(java.util.stream.Collectors.toMap(Tag::key, Tag::value));
    }

    @Test
    void theRequestHasTheProfileTheShutdownBehaviorTheImageAndTheType() {
        FakeEc2 ec2 = new FakeEc2();
        String id = launcher(ec2, settings("t3.micro", 9)).launch("t3.micro", Launcher.CreditMode.STANDARD,
                Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m1", Instances.NAME, "dsp-ocr worker"), "#!/bin/bash\necho hi\n");
        assertEquals(1, ec2.runRequests.size());
        RunInstancesRequest request = ec2.runRequests.get(0);
        assertEquals("LabInstanceProfile", request.iamInstanceProfile().name());
        assertEquals(ShutdownBehavior.TERMINATE, request.instanceInitiatedShutdownBehavior());
        assertEquals("ami-0abc", request.imageId());
        assertEquals("t3.micro", request.instanceTypeAsString());
        assertEquals(1, request.minCount());
        assertEquals(1, request.maxCount());
        assertNull(request.keyName());
        assertTrue(request.securityGroupIds().isEmpty() && request.securityGroups().isEmpty());
        assertEquals("pending", ec2.stateOf(id));
    }

    @Test
    void theTagsAreInTheRequestItselfAndNoLaterCallAddsThem() {
        FakeEc2 ec2 = new FakeEc2();
        Map<String, String> tags = Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m1", Instances.NAME, "dsp-ocr worker");
        String id = launcher(ec2, settings("t3.micro", 9)).launch("t3.micro", Launcher.CreditMode.STANDARD, tags, "#!/bin/bash\n");
        assertEquals(tags, tagsOf(ec2.runRequests.get(0)));
        assertEquals(tags, ec2.tagsOf(id));
        assertTrue(ec2.tagRequests.isEmpty());
    }

    @Test
    void theUserDataIsTheScriptEncodedAsBase64() {
        FakeEc2 ec2 = new FakeEc2();
        launcher(ec2, settings("t3.micro", 9)).launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\necho hi\n");
        String sent = ec2.runRequests.get(0).userData();
        assertEquals("#!/bin/bash\necho hi\n", new String(Base64.getDecoder().decode(sent), StandardCharsets.UTF_8));
    }

    @Test
    void extraTagsOfATestAreAddedToEveryLaunch() {
        FakeEc2 ec2 = new FakeEc2();
        Launcher launcher = new Launcher(ec2, new Instances(ec2), settings("t3.micro", 9), Map.of(Instances.TEST_RUN, "run-1"));
        String id = launcher.launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "manager"), "#!/bin/bash\n");
        assertEquals("run-1", ec2.tagsOf(id).get(Instances.TEST_RUN));
        assertEquals("manager", ec2.tagsOf(id).get(Instances.ROLE));
    }

    /** Task 8.4 (0024, "The CPU credit mode"): a manager is standard, a worker unlimited; the caller says which. */
    @Test
    void aT3InstanceLaunchedAsStandardGetsTheStandardCreditMode() {
        FakeEc2 ec2 = new FakeEc2();
        launcher(ec2, settings("t3.small", 9)).launch("t3.small", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "manager"), "#!/bin/bash\n");
        assertEquals("standard", ec2.runRequests.get(0).creditSpecification().cpuCredits());
    }

    @Test
    void aT3InstanceLaunchedAsUnlimitedGetsTheUnlimitedCreditMode() {
        FakeEc2 ec2 = new FakeEc2();
        launcher(ec2, settings("t3.small", 9)).launch("t3.small", Launcher.CreditMode.UNLIMITED, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n");
        assertEquals("unlimited", ec2.runRequests.get(0).creditSpecification().cpuCredits());
    }

    @Test
    void aTypeThatIsNotT3SetsNoCreditModeWhateverTheModeAsked() {
        for (Launcher.CreditMode mode : Launcher.CreditMode.values()) {
            FakeEc2 ec2 = new FakeEc2();
            launcher(ec2, settings("t2.micro", 9)).launch("t2.micro", mode, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n");
            assertNull(ec2.runRequests.get(0).creditSpecification(), mode.toString());
        }
    }

    @Test
    void aFullCapLaunchesNothing() {
        FakeEc2 ec2 = new FakeEc2();
        fill(ec2, 9);
        Launcher.CapReachedException full = assertThrows(Launcher.CapReachedException.class,
                () -> launcher(ec2, settings("t3.micro", 9)).launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n"));
        assertEquals(9, full.count());
        assertEquals(9, full.cap());
        assertTrue(ec2.runRequests.isEmpty());
    }

    @Test
    void oneFreeSlotLaunchesOneInstance() {
        FakeEc2 ec2 = new FakeEc2();
        fill(ec2, 8);
        launcher(ec2, settings("t3.micro", 9)).launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n");
        assertEquals(1, ec2.runRequests.size());
        assertEquals(9, new Instances(ec2).system().size());
    }

    @Test
    void aStoppedInstanceIsCountedAndATerminatedOneIsNot() {
        FakeEc2 ec2 = new FakeEc2();
        fill(ec2, 8);
        ec2.add("stopped", Map.of(Instances.ROLE, "worker"));
        Launcher launcher = launcher(ec2, settings("t3.micro", 9));
        assertThrows(Launcher.CapReachedException.class,
                () -> launcher.launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n"));
        ec2.add("terminated", Map.of(Instances.ROLE, "worker"));
        // The stopped one still holds the last place; ending it frees it.
        ec2.setState(ec2.instanceIds().get(8), "terminated");
        launcher.launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n");
        assertEquals(1, ec2.runRequests.size());
    }

    /** Never more than 19 instances: 20 deactivate the account, so the 20th is never launched whatever the cap says. */
    @Test
    void aCapOf19With19InstancesLaunchesNothing() {
        FakeEc2 ec2 = new FakeEc2();
        fill(ec2, 19);
        assertThrows(Launcher.CapReachedException.class,
                () -> launcher(ec2, settings("t3.micro", 19)).launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n"));
        assertTrue(ec2.runRequests.isEmpty());
    }

    @Test
    void the19thInstanceIsLaunchedAndNotTheNext() {
        FakeEc2 ec2 = new FakeEc2();
        fill(ec2, 18);
        Launcher launcher = launcher(ec2, settings("t3.micro", 19));
        launcher.launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n");
        assertEquals(19, ec2.instanceCount());
        assertThrows(Launcher.CapReachedException.class,
                () -> launcher.launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n"));
        assertEquals(19, ec2.instanceCount());
    }

    @Test
    void eachInstanceHasItsOwnRequestAndItsOwnCount() {
        FakeEc2 ec2 = new FakeEc2();
        Launcher launcher = launcher(ec2, settings("t3.micro", 9));
        launcher.launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n");
        launcher.launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n");
        assertEquals(2, ec2.runRequests.size());
        assertEquals(2, ec2.describeRequests.size());
        assertTrue(ec2.runRequests.stream().allMatch(r -> r.minCount() == 1 && r.maxCount() == 1));
    }

    @Test
    void aFailedLaunchThrowsAndLaunchesNothing() {
        FakeEc2 ec2 = new FakeEc2();
        ec2.failNext("runInstances", Ec2Exception.builder().message("InsufficientInstanceCapacity").build());
        assertThrows(Ec2Exception.class,
                () -> launcher(ec2, settings("t3.micro", 9)).launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n"));
        assertEquals(0, ec2.instanceCount());
    }

    @Test
    void aFailedCountLaunchesNothing() {
        FakeEc2 ec2 = new FakeEc2();
        ec2.failNext("describeInstances", Ec2Exception.builder().message("RequestLimitExceeded").build());
        assertThrows(Ec2Exception.class,
                () -> launcher(ec2, settings("t3.micro", 9)).launch("t3.micro", Launcher.CreditMode.STANDARD, Map.of(Instances.ROLE, "worker"), "#!/bin/bash\n"));
        assertTrue(ec2.runRequests.isEmpty());
        assertFalse(ec2.instanceCount() > 0);
    }
}
