package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeEc2;
import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Message;
import dsp.ocr.common.MessageCodec;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Storage;
import dsp.ocr.common.Terminate;
import dsp.ocr.common.UserData;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.ec2.model.RunInstancesRequest;

/**
 * Tasks 3.2 to 3.4 of ec2-deployment (0002, 0003, 0009, 0020): the manager check, the JARs, the launch, a full system and a
 * failed launch, on the fakes. No test launches a real instance.
 */
class TaskRunEc2Test {
    private static final String BUCKET = FakeManager.BUCKET;
    private static final UUID TASK = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final String FOLDER = "tasks/" + TASK + "/";

    @TempDir
    Path dir;

    private final FakeSqs sqs = new FakeSqs();
    private final FakeS3 s3 = new FakeS3();
    private final FakeEc2 ec2 = new FakeEc2();
    private final Queues queues = new Queues(sqs, line -> { });
    private final FakeManager manager = new FakeManager(sqs, s3).install();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    private final MessageCodec codec = new MessageCodec();
    private final List<String> events = new ArrayList<>();
    private Path jars;

    @BeforeEach
    void setUp() throws IOException {
        ec2.setClock(TestEc2.CLOCK);
        jars = dir.resolve("dist");
        Files.createDirectories(jars);
        Files.writeString(jars.resolve("manager.jar"), "manager");
        Files.writeString(jars.resolve("worker.jar"), "worker");
        sqs.afterSend(request -> events.add("sent " + type(request.messageBody())));
    }

    private String type(String body) {
        try {
            return codec.decode(body).getClass().getSimpleName();
        } catch (RuntimeException e) {
            return "?";
        }
    }

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    private int run(boolean terminate, int cap, int managerClientsN) throws IOException {
        Path input = dir.resolve("input.txt");
        Files.writeString(input, "http://x/1.png\nhttp://x/2.png\nhttp://x/3.png\n");
        LocalAppArguments args = LocalAppArguments.parse(terminate
                ? new String[] {input.toString(), dir.resolve("out.html").toString(), Integer.toString(managerClientsN), "5", "terminate"}
                : new String[] {input.toString(), dir.resolve("out.html").toString(), Integer.toString(managerClientsN), "5"});
        ClientAws aws = new ClientAws(queues, new Storage(s3), QueueNames.SYSTEM, BUCKET, "us-east-1");
        ClientEc2 clientEc2 = TestEc2.over(ec2, s3, BUCKET, cap, jars);
        RunLog log = new RunLog(events::add, events::add, events::add);
        return new TaskRun(args, aws, clientEc2, TASK, d -> { }, err, log).run();
    }

    private int run() throws IOException {
        return run(false, 9, 2);
    }

    private void fillWithWorkers(int count) {
        for (int i = 0; i < count; i++) {
            ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.MANAGER_ID, "m-other"));
        }
    }

    private List<Message> sent() {
        List<Message> messages = new ArrayList<>();
        sqs.sendRequests.forEach(r -> messages.add(codec.decode(r.messageBody())));
        return messages;
    }

    private boolean newTaskWasSent() {
        return sent().stream().anyMatch(m -> m instanceof NewTask);
    }

    private boolean terminateWasSent() {
        return sent().stream().anyMatch(m -> m instanceof Terminate);
    }

    private boolean responseQueueExists() {
        return queues.findQueueUrl(QueueNames.SYSTEM.response(TASK)).isPresent();
    }

    // ---- 3.2 the check: one read of the tags, and nothing launched when a manager is available

    @Test
    void anAvailableManagerMeansNoLaunchNoUploadAndTheTaskIsSent() throws IOException {
        ec2.add("running", TestEc2.managerTags("active", TestEc2.NOW.minusSeconds(40), 1, 2));
        assertEquals(0, run());
        assertTrue(ec2.runRequests.isEmpty());
        assertTrue(s3.keys(BUCKET).stream().noneMatch(k -> k.startsWith("jars/")));
        assertTrue(newTaskWasSent());
    }

    @Test
    void theTagsAreReadInOneCall() throws IOException {
        ec2.add("running", TestEc2.managerTags("active", TestEc2.NOW.minusSeconds(40), 1, 2));
        assertEquals(0, run());
        assertEquals(1, ec2.describeRequests.size());
    }

    @Test
    void aManagerThatIsStaleFullOrShuttingDownDoesNotCountAndOneIsLaunched() throws IOException {
        ec2.add("running", TestEc2.managerTags("active", TestEc2.NOW.minusSeconds(120), 0, 2));
        ec2.add("running", TestEc2.managerTags("active", TestEc2.NOW.minusSeconds(10), 2, 2));
        ec2.add("running", TestEc2.managerTags("shutting-down", TestEc2.NOW.minusSeconds(10), 0, 2));
        assertEquals(0, run());
        assertEquals(1, ec2.runRequests.size());
    }

    @Test
    void aWorkerOrAnInstanceOfAnotherProjectIsNotAManager() throws IOException {
        ec2.add("running", Map.of(Instances.ROLE, "worker", Instances.STATUS, "active",
                Instances.HEARTBEAT, TestEc2.NOW.toString(), Instances.CLIENTS, "0", Instances.CAPACITY, "2"));
        ec2.add("running", Map.of("Name", "another project"));
        assertEquals(0, run());
        assertEquals(1, ec2.runRequests.size());
    }

    // ---- 3.3 the JARs

    @Test
    void theJarsAreUploadedBeforeTheManagerIsLaunched() throws IOException {
        assertEquals(0, run());
        assertTrue(s3.keys(BUCKET).contains("jars/manager.jar"));
        assertTrue(s3.keys(BUCKET).contains("jars/worker.jar"));
        assertEquals(1, ec2.runRequests.size());
    }

    @Test
    void theJarsThatAreTheSameAreNotUploadedAgain() throws IOException {
        assertEquals(0, run());
        s3.putRequests.clear();
        ec2.instanceIds().forEach(id -> ec2.setState(id, "terminated"));
        manager.newTask = null;
        assertEquals(0, run());
        assertTrue(s3.putRequests.stream().noneMatch(r -> r.key().startsWith("jars/")));
    }

    @Test
    void aMissingLocalJarIsAFailedStepAndNothingIsLaunchedOrSent() throws IOException {
        Files.delete(jars.resolve("worker.jar"));
        assertEquals(1, run());
        assertTrue(err().contains("uploading the JARs"), err());
        assertTrue(err().contains("worker.jar"), err());
        assertTrue(ec2.runRequests.isEmpty());
        assertFalse(newTaskWasSent());
        assertTrue(err().contains("Left in AWS"), err());
    }

    // ---- 3.4 the launch

    @Test
    void noManagerAndAFreeSlotLaunchesOneManagerAndThenTheTaskIsSent() throws IOException {
        assertEquals(0, run(false, 9, 2));
        assertEquals(1, ec2.runRequests.size());
        assertTrue(newTaskWasSent());
        int launched = events.stream().filter(e -> e.contains("launched the manager")).findFirst().map(events::indexOf).orElseThrow();
        int sentTask = events.indexOf("sent NewTask");
        assertTrue(launched < sentTask, events.toString());
    }

    @Test
    void theManagerIsLaunchedAsStartingWithTheCapacityOneClientAndTheLaunchTimeAsHeartbeat() throws IOException {
        assertEquals(0, run(false, 9, 2));
        RunInstancesRequest request = ec2.runRequests.get(0);
        Map<String, String> tags = new java.util.HashMap<>();
        request.tagSpecifications().get(0).tags().forEach(t -> tags.put(t.key(), t.value()));
        assertEquals("manager", tags.get(Instances.ROLE));
        assertEquals("starting", tags.get(Instances.STATUS));
        assertEquals(TestEc2.NOW.toString(), tags.get(Instances.HEARTBEAT));
        assertEquals("2", tags.get(Instances.CAPACITY));
        assertEquals("1", tags.get(Instances.CLIENTS));
        assertEquals("t3.small", request.instanceTypeAsString());
        assertEquals("LabInstanceProfile", request.iamInstanceProfile().name());
        // The manager mostly waits for queues: standard (0024, task 8.4).
        assertEquals("standard", request.creditSpecification().cpuCredits());
    }

    @Test
    void theManagersUserDataHasTheSettingsAndTheClientsTwoNValues() throws IOException {
        assertEquals(0, run(false, 9, 2));
        String sent = new String(Base64.getDecoder().decode(ec2.runRequests.get(0).userData()), StandardCharsets.UTF_8);
        assertEquals(UserData.forManager(TestEc2.settings(BUCKET, 9), 2, 5), sent);
        assertTrue(sent.contains("manager.clients.n=2") && sent.contains("worker.files.n=5"));
    }

    @Test
    void aSecondClientDoesNotLaunchAnotherManagerWhileTheFirstIsStarting() throws IOException {
        assertEquals(0, run(false, 9, 2));
        assertEquals(1, ec2.runRequests.size());
        manager.newTask = null;   // the fake manager answers one new task at a time
        assertEquals(0, run(false, 9, 2));   // the first manager: starting, 1 client of 2
        assertEquals(1, ec2.runRequests.size());
    }

    @Test
    void withACapacityOfOneASecondClientLaunchesItsOwnManager() throws IOException {
        assertEquals(0, run(false, 9, 1));
        assertEquals(1, ec2.runRequests.size());
        manager.newTask = null;
        assertEquals(0, run(false, 9, 1));   // the first manager: starting, 1 client of 1: full
        assertEquals(2, ec2.runRequests.size());
    }

    // ---- 3.4 a full system

    @Test
    void aFullSystemLaunchesNothingSendsNoTaskDeletesWhatItCreatedAndExitsWith1() throws IOException {
        fillWithWorkers(9);
        assertEquals(1, run(false, 9, 2));
        assertTrue(ec2.runRequests.isEmpty());
        assertFalse(newTaskWasSent());
        assertTrue(err().contains("the system is full"), err());
        assertTrue(err().contains("Try again later"), err());
        assertTrue(err().contains("9 of 9"), err());
        assertFalse(responseQueueExists());
        assertTrue(s3.keys(BUCKET).stream().noneMatch(k -> k.startsWith(FOLDER)));
        assertTrue(err().contains("Nothing was left in AWS"), err());
    }

    @Test
    void aFullSystemStillSendsTerminateWhenGiven() throws IOException {
        fillWithWorkers(9);
        assertEquals(1, run(true, 9, 2));
        assertTrue(terminateWasSent());
    }

    @Test
    void aStoppedInstanceHoldsAPlaceUnderTheCap() throws IOException {
        fillWithWorkers(8);
        ec2.add("stopped", Map.of(Instances.ROLE, "worker"));
        assertEquals(1, run());
        assertTrue(err().contains("the system is full"), err());
    }

    // ---- 3.4 a failed launch

    @Test
    void aFailedLaunchSendsNoTaskDeletesWhatItCreatedAndSaysTryAgainLater() throws IOException {
        ec2.failNext("runInstances", TestErrors.ec2WithCode("InsufficientInstanceCapacity"));
        assertEquals(1, run());
        assertFalse(newTaskWasSent());
        assertTrue(err().contains("launching the manager: the launch failed"), err());
        assertTrue(err().contains("InsufficientInstanceCapacity"), err());
        assertTrue(err().contains("Try again later"), err());
        assertFalse(responseQueueExists());
        assertTrue(s3.keys(BUCKET).stream().noneMatch(k -> k.startsWith(FOLDER)));
        assertEquals(0, ec2.instanceCount());
    }

    @Test
    void aFailedLaunchStillSendsTerminateWhenGiven() throws IOException {
        ec2.failNext("runInstances", SdkClientException.create("no route to host"));
        assertEquals(1, run(true, 9, 2));
        assertTrue(terminateWasSent());
    }

    @Test
    void aFailedReadOfTheTagsIsAFailedStepThatLeavesWhatWasCreated() throws IOException {
        ec2.failNext("describeInstances", TestErrors.ec2WithCode("RequestLimitExceeded"));
        assertEquals(1, run());
        assertTrue(err().contains("reading the tags of the managers"), err());
        assertTrue(err().contains("Left in AWS"), err());
        assertTrue(ec2.runRequests.isEmpty());
    }

    // ---- 3.4 access failures in an EC2 call: as in SQS and S3 (0020)

    @Test
    void unauthorizedOperationOnTheLaunchStopsTheClientLikeAnAccessFailure() throws IOException {
        ec2.failNext("runInstances", TestErrors.ec2WithCode("UnauthorizedOperation"));
        assertEquals(1, run(true, 9, 2));
        assertTrue(err().contains("AWS refused the credentials or the permissions (launching the manager)"), err());
        assertTrue(err().contains("UnauthorizedOperation"), err());
        assertTrue(err().contains("terminate was not sent"), err());
        assertFalse(terminateWasSent());
        assertFalse(newTaskWasSent());
    }

    @Test
    void expiredCredentialsOnTheReadOfTheTagsStopTheClient() throws IOException {
        ec2.failNext("describeInstances", TestErrors.ec2WithCode("ExpiredToken"));
        assertEquals(1, run(true, 9, 2));
        assertTrue(err().contains("the AWS credentials have expired (reading the tags of the managers)"), err());
        assertFalse(terminateWasSent());
        assertTrue(ec2.runRequests.isEmpty());
    }

    @Test
    void unauthorizedOperationOnTheReadOfTheTagsStopsTheClient() throws IOException {
        ec2.failNext("describeInstances", TestErrors.ec2WithCode("UnauthorizedOperation"));
        assertEquals(1, run());
        assertTrue(err().contains("AWS refused the credentials or the permissions"), err());
    }
}
