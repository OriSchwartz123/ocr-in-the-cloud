package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.Done;
import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.Message;
import dsp.ocr.common.MessageCodec;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Storage;
import dsp.ocr.common.Terminate;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;

/** Tasks 5.1 to 8.2 of client-aws-wiring: every step and every failure of 0020, on the fakes, with no waiting. */
class TaskRunTest {
    private static final String BUCKET = FakeManager.BUCKET;
    private static final UUID TASK = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final String FOLDER = "tasks/" + TASK + "/";

    @TempDir
    Path dir;

    private final FakeSqs sqs = new FakeSqs();
    private final FakeS3 s3 = new FakeS3();
    private final List<String> decodeLog = new ArrayList<>();
    private final Queues queues = new Queues(sqs, decodeLog::add);
    private final QueueNames names = QueueNames.SYSTEM;
    private final FakeManager manager = new FakeManager(sqs, s3).install();
    private final List<Duration> pauses = new ArrayList<>();
    private final List<String> infoLog = new ArrayList<>();
    private final List<String> warnLog = new ArrayList<>();
    private final List<String> errorLog = new ArrayList<>();
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    private final MessageCodec codec = new MessageCodec();

    private Path input;
    private Path output;
    private String inputQueueUrl;

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    private int run(boolean terminate) throws IOException {
        input = dir.resolve("my images.txt");
        Files.writeString(input, "http://x/1.png\nhttp://x/2.png\nhttp://x/3.png\n");
        output = dir.resolve("out.html");
        LocalAppArguments args = LocalAppArguments.parse(terminate
                ? new String[] {input.toString(), output.toString(), "2", "5", "terminate"}
                : new String[] {input.toString(), output.toString(), "2", "5"});
        return run(args);
    }

    private int run(LocalAppArguments args) {
        output = Path.of(args.outputFile());
        RunLog log = new RunLog(infoLog::add, warnLog::add, errorLog::add);
        ClientAws aws = new ClientAws(queues, new Storage(s3), names, BUCKET, "us-east-1");
        return new TaskRun(args, aws, TestEc2.neverLaunching(s3, BUCKET), TASK, this::pause, err, log).run();
    }

    /** Records a pause; a loop that never ends fails the test instead of filling the memory. */
    private void pause(Duration duration) {
        pauses.add(duration);
        if (pauses.size() > 50) {
            throw new IllegalStateException("more than 50 pauses: a loop that never ends");
        }
    }

    private String responseQueueUrl() {
        return queues.findQueueUrl(names.response(TASK)).orElseThrow();
    }

    private List<Message> sentMessages() {
        List<Message> messages = new ArrayList<>();
        for (var request : sqs.sendRequests) {
            try {
                messages.add(codec.decode(request.messageBody()));
            } catch (RuntimeException e) {
                // not a message of the protocol (a test's garbage)
            }
        }
        return messages;
    }

    private List<Terminate> terminates() {
        return sentMessages().stream().filter(m -> m instanceof Terminate).map(m -> (Terminate) m).toList();
    }

    private List<String> filesInDir() throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    // ---- 5.1 startup

    @Test
    void withNothingInTheFakesTheBucketAndTheInputQueueAreCreated() throws IOException {
        assertEquals(0, run(false));
        assertTrue(s3.bucketExists(BUCKET));
        String url = queues.findQueueUrl("dsp-ocr-input").orElseThrow();
        assertEquals(java.util.Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, "60"), sqs.attributesOf(url));
    }

    @Test
    void anExistingBucketAndInputQueueKeepTheirObjectsAndMessages() throws IOException {
        s3.put(BUCKET, "keep/me", new byte[] {1});
        String url = queues.createInputQueue(names);
        queues.send(url, new Terminate(UUID.randomUUID()));
        assertEquals(0, run(false));
        assertTrue(s3.keys(BUCKET).contains("keep/me"));
        // the old message, and the new task that nobody consumed
        assertEquals(2, sqs.messageCount(url));
    }

    @Test
    void theInputFileIsUploadedByteForByteUnderAKeyWithoutItsName() throws IOException {
        assertEquals(0, run(false));
        assertEquals(Files.readString(input), new String(manager.inputFileBytes, StandardCharsets.UTF_8));
        assertEquals(new S3Location(BUCKET, FOLDER + "input.txt"), manager.newTask.inputFile());
        for (String key : manager.keysAtNewTask) {
            assertFalse(key.contains("my images"), key);
        }
    }

    @Test
    void everythingWasCreatedBeforeTheNewTaskWasSent() throws IOException {
        assertEquals(0, run(false));
        assertTrue(manager.keysAtNewTask.contains(FOLDER + "input.txt"));
        assertTrue(manager.responseQueueExistedAtNewTask);
        assertEquals(List.of("dsp-ocr-input", "dsp-ocr-response-" + TASK),
                sqs.createRequests.stream().map(r -> r.queueName()).toList());
        assertEquals(1, s3.createRequests.size());
    }

    @Test
    void theNewTaskHasTheFieldsOfTheRun() throws IOException {
        assertEquals(0, run(false));
        NewTask task = manager.newTask;
        assertEquals(TASK, task.taskId());
        assertTrue(task.responseQueueUrl().endsWith("/dsp-ocr-response-" + TASK));
        assertEquals(5, task.workerFilesN());
        assertEquals(2, task.managerClientsN());
    }

    // ---- 5.2 a failed startup step

    private record StartupCase(String name, String step, List<String> leftovers) {
    }

    private void armStartupFailure(int which) {
        SdkClientException failure = SdkClientException.create("network down");
        switch (which) {
            case 0 -> s3.failNext("createBucket", failure);
            case 1 -> sqs.failNext("createQueue", failure);
            case 2 -> s3.failNext("putObject", failure);
            case 3 -> sqs.failAfter("createQueue", 1, failure);
            default -> sqs.failNext("sendMessage", failure);
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4})
    void aFailedStartupStepStopsTheRunAndListsWhatWasCreated(int which) throws IOException {
        armStartupFailure(which);
        assertEquals(1, run(false));
        String[] steps = {"creating the bucket", "creating the shared input queue", "uploading the input file",
            "creating the response queue", "sending the new task"};
        assertTrue(err().contains("Error: " + steps[which]), err());
        assertTrue(err().contains("network down"), err());
        boolean folder = which >= 3;
        boolean queue = which >= 4;
        assertEquals(folder, err().contains("the task folder " + FOLDER), err());
        assertEquals(queue, err().contains("the response queue dsp-ocr-response-" + TASK), err());
        assertEquals(!folder, err().contains("Nothing was left in AWS."), err());
        // the steps after the failed one were not done
        assertEquals(which >= 3, s3.bucketExists(BUCKET) && s3.keys(BUCKET).contains(FOLDER + "input.txt"));
        assertEquals(which >= 4, sqs.queueUrls().stream().anyMatch(u -> u.endsWith("/dsp-ocr-response-" + TASK)));
        assertEquals(0, sqs.sendRequests.stream().filter(r -> r.messageBody().contains("done")).count());
        assertFalse(Files.exists(output));
        assertEquals(List.of(), pauses);
        assertEquals(List.of(), terminates());
    }

    @Test
    void afterAFailedBucketNoQueueIsCreated() throws IOException {
        s3.failNext("createBucket", SdkClientException.create("network down"));
        assertEquals(1, run(false));
        assertEquals(List.of(), sqs.queueUrls());
    }

    @Test
    void afterAFailedInputQueueNothingIsUploaded() throws IOException {
        sqs.failNext("createQueue", SdkClientException.create("network down"));
        assertEquals(1, run(false));
        assertEquals(List.of(), s3.keys(BUCKET));
    }

    // ---- 6.1 the waiting loop

    @Test
    void itsOwnDoneMessageEndsTheLoopAndIsStillInTheQueueThen() throws IOException {
        int[] inQueue = {-1};
        assertEquals(0, runWithProbe(inQueue));
        assertEquals(1, inQueue[0]);
        assertEquals(List.of(), pauses);
    }

    /** Runs with a log that counts the done messages in the response queue at the moment the client reports it. */
    private int runWithProbe(int[] inQueue) throws IOException {
        input = dir.resolve("input.txt");
        Files.writeString(input, "http://x/1.png\n");
        output = dir.resolve("out.html");
        LocalAppArguments args = LocalAppArguments.parse(new String[] {input.toString(), output.toString(), "2", "5"});
        RunLog log = new RunLog(line -> {
            infoLog.add(line);
            if (line.contains("done message received")) {
                inQueue[0] = sqs.messageCount(responseQueueUrl());
            }
        }, warnLog::add, errorLog::add);
        ClientAws aws = new ClientAws(queues, new Storage(s3), names, BUCKET, "us-east-1");
        return new TaskRun(args, aws, TestEc2.neverLaunching(s3, BUCKET), TASK, this::pause, err, log).run();
    }

    @Test
    void aDoneMessageOfAnotherTaskIsLoggedDeletedAndTheLoopGoesOn() throws IOException {
        UUID other = UUID.fromString("00000000-0000-4000-8000-000000000001");
        manager.bodiesBeforeDone.add(codec.encode(new Done(other, new S3Location(BUCKET, "tasks/" + other + "/s"))));
        assertEquals(0, run(false));
        assertEquals(1, errorLog.size(), errorLog.toString());
        String line = errorLog.get(0);
        assertTrue(line.contains("dsp-ocr-response-" + TASK), line);
        assertTrue(line.contains("sqsMessageId="), line);
        assertTrue(line.contains(TASK.toString()) && line.contains(other.toString()), line);
        assertTrue(Files.exists(output));
    }

    @Test
    void aBodyThatIsNotAMessageIsLoggedAndDeletedByTheReceiveAndTheLoopGoesOn() throws IOException {
        manager.bodiesBeforeDone.add("hello");
        assertEquals(0, run(false));
        assertEquals(1, decodeLog.size(), decodeLog.toString());
        assertTrue(decodeLog.get(0).contains("hello"), decodeLog.get(0));
        assertEquals(List.of(), pauses);
    }

    @Test
    void aFailedReceiveIsLoggedAndTheNextRoundComesAfterOnePauseOf20Seconds() throws IOException {
        manager.sendsDone = true;
        manager.afterDone = task -> sqs.failNext("receiveMessage", SdkClientException.create("network down"));
        assertEquals(0, run(false));
        assertEquals(List.of(Duration.ofSeconds(20)), pauses);
        assertEquals(1, warnLog.size(), warnLog.toString());
        assertTrue(warnLog.get(0).contains("SdkClientException"), warnLog.get(0));
    }

    @Test
    void emptyRoundsCauseNoPause() throws IOException {
        manager.emptyRoundsBeforeDone = 3;
        assertEquals(0, run(false));
        assertEquals(List.of(), pauses);
        assertEquals(4, sqs.receiveRequests.size());
    }

    @Test
    void aDeletedResponseQueueStopsTheLoopWithItsOwnMessage() throws IOException {
        manager.sendsDone = false;
        manager.afterDone = task -> sqs.deleteQueue(r -> r.queueUrl(task.responseQueueUrl()));
        assertEquals(1, run(false));
        assertTrue(err().contains("the response queue was deleted while the client waited"), err());
        assertEquals(1, sqs.receiveRequests.size());
        assertEquals(List.of(), pauses);
    }

    // ---- 7.1 the summary file and the HTML

    @Test
    void theSummaryAtAnyKeyGivesTheHtmlOfItsThreeLines() throws IOException {
        assertEquals(0, run(false));
        String html = Files.readString(output, StandardCharsets.UTF_8);
        assertTrue(html.contains("<p><img src=\"http://x/1.png\"><br>text of image 1 שלום</p>"), html);
        assertTrue(html.contains("<p>http://x/2.png not an image</p>"), html);
        assertTrue(html.contains("<p><img src=\"http://x/3.png\"><br>text of image 3 שלום</p>"), html);
    }

    @Test
    void aSummaryFileThatDoesNotExistNamesTheBucketAndTheKeyAndWritesNothing() throws IOException {
        manager.summaryFile = task -> null;
        assertEquals(1, run(false));
        assertTrue(err().contains("summary file s3://bucket/" + FOLDER + "any-name does not exist"), err());
        assertFalse(Files.exists(output));
    }

    @Test
    void aSummaryFileThatIsNotUtf8NamesTheBucketAndTheKeyButNoLine() throws IOException {
        manager.summaryFile = task -> {
            byte[] first = "{}\n".getBytes(StandardCharsets.UTF_8);
            byte[] bytes = new byte[first.length + 3];
            System.arraycopy(first, 0, bytes, 0, first.length);
            bytes[first.length] = 'x';
            bytes[first.length + 1] = (byte) 0xFF;
            bytes[first.length + 2] = '\n';
            return bytes;
        };
        assertEquals(1, run(false));
        assertTrue(err().contains("summary file s3://bucket/" + FOLDER + "any-name is not valid UTF-8"), err());
        assertFalse(err().contains("summary file line"), err());
        assertFalse(Files.exists(output));
    }

    // ---- 7.2 a failed HTML build

    private void brokenSecondLine() {
        manager.summaryFile = task -> {
            String good = new String(FakeManager.defaultSummary(task), StandardCharsets.UTF_8).split("\n")[0];
            return (good + "\nnot json\n").getBytes(StandardCharsets.UTF_8);
        };
    }

    @Test
    void aBrokenSummaryLeavesTheDoneMessageTheQueueAndTheFolderAndListsThem() throws IOException {
        brokenSecondLine();
        assertEquals(1, run(false));
        assertTrue(err().contains("summary file line 2"), err());
        assertTrue(err().contains("the response queue dsp-ocr-response-" + TASK), err());
        assertTrue(err().contains("the task folder " + FOLDER), err());
        assertTrue(err().contains("the done message"), err());
        assertEquals(1, sqs.messageCount(responseQueueUrl()));
        assertTrue(s3.keys(BUCKET).contains(FOLDER + "input.txt"));
        assertFalse(Files.exists(output));
    }

    @Test
    void anOutputFolderThatDisappearedGivesADifferentMessageWithTheSameLeftovers() throws IOException {
        Path sub = Files.createDirectory(dir.resolve("sub"));
        input = dir.resolve("input.txt");
        Files.writeString(input, "http://x/1.png\n");
        LocalAppArguments args = LocalAppArguments.parse(
                new String[] {input.toString(), sub.resolve("out.html").toString(), "2", "5"});
        Files.delete(sub);
        assertEquals(1, run(args));
        assertTrue(err().contains("the HTML could not be written"), err());
        assertFalse(err().contains("summary file is broken"), err());
        assertTrue(err().contains("the response queue dsp-ocr-response-" + TASK), err());
        assertTrue(err().contains("the task folder " + FOLDER), err());
        assertTrue(err().contains("the done message"), err());
    }

    // ---- 7.3 the cleanup

    @Test
    void aSuccessfulRunDeletesTheDoneMessageTheQueueAndTheTaskFolderOnly() throws IOException {
        s3.put(BUCKET, "tasks/other-task/x", new byte[] {1});
        assertEquals(0, run(false));
        assertFalse(sqs.queueExists(manager.newTask.responseQueueUrl()));
        assertEquals(List.of("tasks/other-task/x"), s3.keys(BUCKET));
        assertEquals("", err());
        assertEquals(1, sqs.deleteRequests.size());
        assertTrue(infoLog.stream().anyMatch(l -> l.contains("output written")), infoLog.toString());
    }

    @Test
    void aFailedDeleteOfTheDoneMessageLeavesTheQueueAndTheFolder() throws IOException {
        manager.afterDone = task -> sqs.failNext("deleteMessage", SdkClientException.create("network down"));
        assertEquals(1, run(false));
        assertTrue(err().contains("Error: deleting the done message"), err());
        assertTrue(sqs.queueExists(manager.newTask.responseQueueUrl()));
        assertTrue(s3.keys(BUCKET).contains(FOLDER + "input.txt"));
        assertTrue(Files.exists(output));
    }

    @Test
    void aFailedDeleteOfTheResponseQueueKeepsTheFolderAndTheOutputFile() throws IOException {
        manager.afterDone = task -> sqs.failNext("deleteQueue", SdkClientException.create("network down"));
        assertEquals(1, run(false));
        assertTrue(err().contains("Error: deleting the response queue"), err());
        assertTrue(err().contains("the response queue dsp-ocr-response-" + TASK), err());
        assertTrue(err().contains("the task folder " + FOLDER), err());
        assertFalse(err().contains("the done message"), err());
        assertTrue(err().contains("output file"), err());
        assertTrue(err().contains("was written"), err());
        assertTrue(Files.exists(output));
        assertTrue(s3.keys(BUCKET).contains(FOLDER + "input.txt"));
    }

    // ---- manager-core, 5.2: a done message with an error

    @Test
    void aDoneMessageWithAnErrorPrintsItWritesNoOutputCleansUpAndExitsWith1() throws IOException {
        manager.errorDescription = "input file not found: bucket/tasks/x/input.txt";

        assertEquals(1, run(false));

        assertTrue(err().contains("the manager could not process the task"), err());
        assertTrue(err().contains("input file not found: bucket/tasks/x/input.txt"), err());
        assertFalse(Files.exists(output), "no output file is written");
        assertTrue(err().contains("Nothing was left in AWS."), err());
        assertFalse(sqs.queueExists(responseQueueUrlOrNull()), "the response queue is deleted");
        assertEquals(List.of(), s3.keys(BUCKET), "the task folder is deleted");
        assertEquals(List.of(), terminates());
        assertTrue(filesInDirNames().stream().noneMatch(n -> n.endsWith(".html")));
    }

    @Test
    void aDoneMessageWithAnErrorStillSendsTerminateWhenItWasGiven() throws IOException {
        manager.errorDescription = "input file could not be read after 3 attempts: SdkClientException";

        assertEquals(1, run(true));

        assertEquals(List.of(new Terminate(TASK)), terminates());
        assertTrue(err().contains("input file could not be read after 3 attempts"), err());
        assertFalse(Files.exists(output));
    }

    private String responseQueueUrlOrNull() {
        return queues.findQueueUrl(names.response(TASK)).orElse("none");
    }

    private List<String> filesInDirNames() throws IOException {
        return filesInDir();
    }

    // ---- 8.1 terminate

    @Test
    void terminateAfterASuccessIsInTheInputQueueAndWasSentAfterTheFolderWasDeleted() throws IOException {
        List<List<String>> keysWhenTerminateSent = new ArrayList<>();
        sqs.afterSend(request -> {
            if (request.messageBody().contains("terminate")) {
                keysWhenTerminateSent.add(s3.keys(BUCKET));
            }
        });
        assertEquals(0, run(true));
        assertEquals(List.of(new Terminate(TASK)), terminates());
        assertEquals(List.of(List.of()), keysWhenTerminateSent);
        assertEquals(1, sqs.messageCount(queues.findQueueUrl("dsp-ocr-input").orElseThrow()) - 1);
    }

    @Test
    void withoutTerminateNoTerminateIsSentAfterASuccess() throws IOException {
        assertEquals(0, run(false));
        assertEquals(List.of(), terminates());
    }

    @Test
    void withoutTerminateNoTerminateIsSentAfterAFailure() throws IOException {
        brokenSecondLine();
        assertEquals(1, run(false));
        assertEquals(List.of(), terminates());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void terminateIsStillSentAfterAFailure(int which) throws IOException {
        switch (which) {
            case 0 -> s3.failAfter("putObject", 0, SdkClientException.create("network down"));
            case 1 -> {
                manager.sendsDone = false;
                manager.afterDone = task -> sqs.deleteQueue(r -> r.queueUrl(task.responseQueueUrl()));
            }
            case 2 -> brokenSecondLine();
            default -> manager.afterDone = task -> sqs.failNext("deleteQueue", SdkClientException.create("network down"));
        }
        assertEquals(1, run(true));
        assertEquals(List.of(new Terminate(TASK)), terminates());
    }

    @Test
    void whenTheBucketFailsAndTheInputQueueExistsTerminateIsSentToItWithNoCreation() throws IOException {
        String url = queues.createInputQueue(names);
        int creations = sqs.createRequests.size();
        s3.failNext("createBucket", SdkClientException.create("network down"));
        assertEquals(1, run(true));
        assertEquals(creations, sqs.createRequests.size());
        assertEquals(List.of(new Terminate(TASK)), terminates());
        assertEquals(1, sqs.messageCount(url));
    }

    @Test
    void whenTheBucketFailsAndThereIsNoInputQueueNothingIsCreatedOrSent() throws IOException {
        s3.failNext("createBucket", SdkClientException.create("network down"));
        assertEquals(1, run(true));
        assertEquals(List.of(), sqs.queueUrls());
        assertEquals(List.of(), terminates());
        assertTrue(warnLog.stream().anyMatch(l -> l.contains("terminate was not sent")
                && l.contains("shared input queue dsp-ocr-input does not exist")), warnLog.toString());
    }

    @Test
    void aFailedTerminateIsReportedAfterASuccessAndTheOutputStays() throws IOException {
        manager.afterDone = task -> sqs.failNext("sendMessage", SdkClientException.create("network down"));
        assertEquals(1, run(true));
        assertTrue(err().contains("terminate was not sent: SdkClientException: network down"), err());
        assertTrue(Files.exists(output));
    }

    @Test
    void aFailedTerminateIsReportedAfterTheEarlierMessage() throws IOException {
        brokenSecondLine();
        manager.afterDone = task -> sqs.failNext("sendMessage", SdkClientException.create("network down"));
        assertEquals(1, run(true));
        assertTrue(err().indexOf("Error:") < err().indexOf("terminate was not sent"), err());
        assertEquals(List.of(), terminates());
    }

    @Test
    void aFailedLookupOfTheInputQueueIsAFailureToSendTerminate() throws IOException {
        s3.failNext("createBucket", SdkClientException.create("network down"));
        sqs.failNext("getQueueUrl", SdkClientException.create("lookup failed"));
        assertEquals(1, run(true));
        assertTrue(err().contains("terminate was not sent: SdkClientException: lookup failed"), err());
    }

    // ---- 8.2 expired credentials

    private void armExpired(int which) {
        switch (which) {
            case 0 -> s3.failNext("createBucket", TestErrors.s3Expired());
            case 1 -> s3.failNext("putObject", TestErrors.s3Expired());
            case 2 -> manager.afterDone = task -> sqs.failNext("receiveMessage", TestErrors.sqsExpired());
            case 3 -> manager.afterDone = task -> s3.failNext("getObject", TestErrors.s3Expired());   // the summary file
            case 4 -> manager.afterDone = task -> s3.failAfter("getObject", 1, TestErrors.s3Expired());   // a text
            default -> manager.afterDone = task -> sqs.failNext("deleteMessage", TestErrors.sqsExpired());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5})
    void expiredCredentialsStopTheRunWithoutAnotherCallOrPause(int which) throws IOException {
        armExpired(which);
        int terminateCandidates = sqs.sendRequests.size();
        assertEquals(1, run(true));
        assertTrue(err().contains("the AWS credentials have expired"), err());
        assertTrue(err().contains("Start a new session"), err());
        assertTrue(err().contains("run the client again"), err());
        assertTrue(err().contains("terminate was not sent."), err());
        assertEquals(List.of(), terminates());
        assertEquals(List.of(), pauses);
        assertEquals(0, terminateCandidates);
        assertTrue(err().contains("Nothing was left in AWS.") || err().contains("Left in AWS:"), err());
        if (which >= 3) {
            assertEquals(1, sqs.messageCount(responseQueueUrl()));   // the cleanup never ran
        }
        if (which == 4 || which == 5) {
            assertTrue(err().contains("the response queue dsp-ocr-response-" + TASK), err());
        }
        if (which == 4) {
            assertFalse(Files.exists(output));
            assertEquals(List.of("tasks/" + TASK + "/any-name", FOLDER + "input.txt", FOLDER + "text-1", FOLDER + "text-2", FOLDER + "text-3")
                    .stream().sorted().toList(), s3.keys(BUCKET));
            assertEquals(List.of(), filesInDir().stream().filter(n -> n.endsWith(".tmp")).toList());
        }
    }

    // ---- 0020, "A permanent access failure": a failure that a retry cannot change stops the run like expired credentials

    @Test
    void accessDeniedInTheWaitingLoopStopsTheRunAndSendsNoTerminate() throws IOException {
        manager.afterDone = task -> sqs.failNext("receiveMessage", TestErrors.sqsDenied());
        assertEquals(1, run(true));
        assertEquals(List.of(), pauses);
        assertEquals(List.of(), terminates());
        assertEquals(0, sqs.receiveRequests.size());   // the failed receive is not recorded, and none follows it
        assertTrue(err().contains("AccessDeniedException"), err());
        assertTrue(err().contains("terminate was not sent."), err());
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3, 4, 5, 6, 7})
    void everyPermanentAccessFailureStopsTheRunInEveryStep(int which) throws IOException {
        switch (which) {
            case 0 -> s3.failNext("createBucket", TestErrors.s3Denied());
            case 1 -> s3.failNext("putObject", TestErrors.s3Denied());
            case 2 -> manager.afterDone = task -> s3.failNext("getObject", TestErrors.s3Denied());                  // summary file
            case 3 -> manager.afterDone = task -> s3.failAfter("getObject", 1, TestErrors.s3Denied());              // a text
            case 4 -> manager.afterDone = task -> sqs.failNext("deleteMessage", TestErrors.sqsDenied());
            case 5 -> manager.afterDone = task -> sqs.failNext("receiveMessage",
                    TestErrors.sqsWithCode("InvalidClientTokenId"));
            case 6 -> s3.failNext("createBucket", TestErrors.s3WithCode("InvalidAccessKeyId"));
            // a wrong secret key, for example a broken copy from AWS Details
            default -> s3.failNext("createBucket", TestErrors.s3WithCode("SignatureDoesNotMatch"));
        }
        assertEquals(1, run(true));
        assertTrue(err().contains("AWS refused the credentials or the permissions"), err());
        assertTrue(err().contains("A retry would not change this"), err());
        assertTrue(err().contains("terminate was not sent."), err());
        assertEquals(List.of(), terminates());
        assertEquals(List.of(), pauses);
        if (which == 3) {
            assertFalse(Files.exists(output));   // the build stopped, it is not "text unreadable"
        }
    }

    @Test
    void aFailureThatMayChangeIsStillRetriedAfterThePause() throws IOException {
        manager.afterDone = task -> sqs.failNext("receiveMessage", TestErrors.sqsWithCode("InternalError"));
        assertEquals(0, run(false));
        assertEquals(List.of(Duration.ofSeconds(20)), pauses);
    }

    @Test
    void expiredCredentialsAtTheLookupOfTheInputQueueStopWithoutSendingTerminate() throws IOException {
        s3.failNext("createBucket", SdkClientException.create("network down"));
        sqs.failNext("getQueueUrl", TestErrors.sqsExpired());
        assertEquals(1, run(true));
        assertTrue(err().contains("the AWS credentials have expired"), err());
        assertTrue(err().contains("terminate was not sent."), err());
        assertEquals(List.of(), terminates());
    }

    @Test
    void expiredCredentialsWithoutTerminateDoNotMentionIt() throws IOException {
        s3.failNext("createBucket", TestErrors.s3Expired());
        assertEquals(1, run(false));
        assertFalse(err().contains("terminate"), err());
    }
}
