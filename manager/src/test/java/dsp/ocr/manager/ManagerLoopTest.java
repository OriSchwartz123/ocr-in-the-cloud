package dsp.ocr.manager;

import static dsp.ocr.manager.ManagerTestEnvironment.waitUntil;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsFailures;
import dsp.ocr.common.Done;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.OcrResult;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.SummaryLine;
import dsp.ocr.common.SummaryLineCodec;
import dsp.ocr.common.Terminate;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;

/**
 * The threads, the jobs and the end of {@code Manager.run}, on the fakes, with a test that plays the worker
 * (manager-core, tasks 4.5 to 4.13).
 */
class ManagerLoopTest {
    private final ManagerTestEnvironment env = new ManagerTestEnvironment();
    private final SummaryLineCodec summaryCodec = new SummaryLineCodec();
    private ManagerTestEnvironment.Running running;

    @AfterEach
    void endTheManager() {
        env.readGate.countDown();
        if (running != null && !running.ended()) {
            // The quickest end: the results queue is gone, which is a failure that will not change (0022).
            try {
                env.sqs.deleteQueue(r -> r.queueUrl(env.resultsQueue));
            } catch (RuntimeException ignored) {
                // already gone
            }
            running.await();
        }
    }

    private ManagerTestEnvironment.Running start(int managerClientsN) {
        env.prepareQueues();
        running = env.new Running(managerClientsN);
        return running;
    }

    /** A task that the test has sent, and the image tasks that it took from the worker queue. */
    private record Started(UUID id, String responseQueue, List<ImageTask> imageTasks) {
    }

    private Started startTask(String content, int expectedImageTasks) {
        UUID id = env.uploadInput(content);
        String response = env.sendNewTask(id);
        waitUntil(() -> env.sqs.messageCount(env.workerQueue) >= expectedImageTasks);
        return new Started(id, response, env.takeImageTasks());
    }

    private void sendResult(ImageTask task) {
        env.queues.send(env.resultsQueue, ManagerTestEnvironment.resultFor(task));
    }

    private List<SummaryLine> summaryLines(Done done) {
        String text = env.summaryText(done);
        List<SummaryLine> lines = new ArrayList<>();
        for (String line : text.split("\n")) {
            if (!line.isEmpty()) {
                lines.add(summaryCodec.decode(line));
            }
        }
        return lines;
    }

    private static List<Integer> numbers(List<SummaryLine> lines) {
        return lines.stream().map(SummaryLine::lineNumber).toList();
    }

    private long inputReceives() {
        synchronized (env.sqs) {
            return env.sqs.receiveRequests.stream().filter(r -> r.queueUrl().equals(env.inputQueue)).count();
        }
    }

    private List<ChangeMessageVisibilityRequest> extensionsOfTheInputQueue() {
        synchronized (env.sqs) {
            return env.sqs.visibilityRequests.stream().filter(r -> r.queueUrl().equals(env.inputQueue)).toList();
        }
    }

    private List<DeleteMessageRequest> deletesOfTheInputQueue() {
        synchronized (env.sqs) {
            return env.sqs.deleteRequests.stream().filter(r -> r.queueUrl().equals(env.inputQueue)).toList();
        }
    }

    // ---- 4.5: the input thread, a new task, the free capacity

    @Test
    void theImageTasksOfAFileWithABlankLineHaveTheRightTaskIdLineNumbersAndLinks() {
        start(2);

        Started task = startTask("http://x/a.png\nhttp://x/b.png\n\nhttp://x/d.png\n", 3);

        assertEquals(List.of(1, 2, 4), task.imageTasks().stream().map(ImageTask::lineNumber).toList());
        assertEquals(List.of("http://x/a.png", "http://x/b.png", "http://x/d.png"),
                task.imageTasks().stream().map(ImageTask::link).toList());
        assertTrue(task.imageTasks().stream().allMatch(t -> t.taskId().equals(task.id())));
    }

    @Test
    void theTaskIsInTheMapBeforeTheFirstImageTaskIsSentSoAResultThatComesAtOnceFindsIt() {
        env.prepareQueues();
        env.playWorker(); // answers every image task in the thread that sends it, before the next one is sent
        running = env.new Running(2);
        UUID id = env.uploadInput("http://x/a.png\nhttp://x/b.png\nhttp://x/c.png\n");

        Done done = env.awaitDone(env.sendNewTask(id));

        assertEquals(List.of(1, 2, 3), numbers(summaryLines(done)));
        assertTrue(env.log.warnings.stream().noneMatch(l -> l.contains("matches no active task")), env.log.warnings.toString());
    }

    @Test
    void withManagerClientsN1NoReceiveFromTheSharedInputQueueIsMadeWhileATaskIsActive() {
        start(1);
        Started first = startTask("http://x/a.png\nhttp://x/b.png\n", 2);
        UUID secondId = env.uploadInput("http://x/c.png\n");
        String secondResponse = env.sendNewTask(secondId);

        long receives = inputReceives();
        ManagerTestEnvironment.pause(250);

        assertEquals(receives, inputReceives(), "a full manager makes no receive from the shared input queue");
        assertEquals(0, env.sqs.messageCount(env.workerQueue), "the second task was not received, so none of its image tasks is sent");

        // The place is freed after the first task's message is deleted: then the second task is received.
        first.imageTasks().forEach(this::sendResult);
        env.awaitDone(first.responseQueue());
        waitUntil(() -> env.sqs.messageCount(env.workerQueue) == 1);
        assertEquals(1, env.takeImageTasks().size());
        assertEquals(0, env.sqs.messageCount(secondResponse));
    }

    @Test
    void theNOfANewTaskMessageIsNotUsedTheManagersOwnArgumentIs() {
        start(2);
        // Two tasks whose messages say managerClientsN 1 (the helper sends 1): both are received, since the manager has 2 places.
        Started a = startTask("http://x/a.png\n", 1);
        Started b = startTask("http://x/b.png\n", 1);

        assertEquals(1, a.imageTasks().size());
        assertEquals(1, b.imageTasks().size());
    }

    @Test
    void theSameTaskReceivedAgainSendsNothingKeepsOnePlaceAndUsesTheNewHandleFromThenOn() {
        env.extendInterval = Duration.ofMillis(30);
        start(2);
        Started task = startTask("http://x/a.png\nhttp://x/b.png\n", 2);
        waitUntil(() -> !extensionsOfTheInputQueue().isEmpty());
        String oldHandle = extensionsOfTheInputQueue().get(0).receiptHandle();
        long receivesBefore = inputReceives();

        env.sqs.makeAllVisible(env.inputQueue); // as if the visibility timeout had passed: the same message is received again
        waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("received again")));

        assertTrue(inputReceives() > receivesBefore);
        assertEquals(0, env.sqs.messageCount(env.workerQueue), "no image task is sent a second time");
        // One place only: with manager-clients-n 2, a second, different task is still received.
        Started other = startTask("http://x/c.png\n", 1);
        assertEquals(1, other.imageTasks().size());

        // The old handle is no longer extended; the new one is.
        ManagerTestEnvironment.pause(100);
        long oldCount = extensionsOfTheInputQueue().stream().filter(r -> r.receiptHandle().equals(oldHandle)).count();
        ManagerTestEnvironment.pause(150);
        assertEquals(oldCount, extensionsOfTheInputQueue().stream().filter(r -> r.receiptHandle().equals(oldHandle)).count());

        // The final delete uses the new handle.
        task.imageTasks().forEach(this::sendResult);
        env.awaitDone(task.responseQueue());
        waitUntil(() -> !deletesOfTheInputQueue().isEmpty());
        assertNotEquals(oldHandle, deletesOfTheInputQueue().get(0).receiptHandle());
    }

    @Test
    void aTaskOfMoreThanTwoSendJobsIsSentAndFinishedWithTheSummaryInOrder() {
        env.prepareQueues();
        env.playWorker();
        running = env.new Running(2);
        StringBuilder links = new StringBuilder();
        // 120 links are three send jobs: 50, 50 and 20. (The fake caps the receives, so the file cannot be much larger.)
        int count = 2 * TaskJobs.LINKS_PER_SEND_JOB + 20;
        for (int i = 1; i <= count; i++) {
            links.append("http://x/").append(i).append(".png\n");
        }
        UUID id = env.uploadInput(links.toString());

        Done done = env.awaitDone(env.sendNewTask(id));

        List<SummaryLine> lines = summaryLines(done);
        assertEquals(count, lines.size());
        assertEquals(java.util.stream.IntStream.rangeClosed(1, count).boxed().toList(), numbers(lines));
    }

    @Test
    void aSecondTaskIsReceivedAndFinishedWhileTheReadOfTheFirstFileIsStillWaiting() throws Exception {
        env.prepareQueues();
        env.playWorker();
        UUID slow = env.uploadInput("http://x/slow.png\n");
        env.gatedKey = slow.toString();
        running = env.new Running(2);
        String slowResponse = env.sendNewTask(slow);
        assertTrue(env.readStarted.await(10, TimeUnit.SECONDS), "the read of the first file has started and waits");

        UUID quick = env.uploadInput("http://x/quick.png\n");
        Done quickDone = env.awaitDone(env.sendNewTask(quick));

        assertEquals(quick, quickDone.taskId());
        assertEquals(0, env.sqs.messageCount(slowResponse), "the first task is still waiting for its file");
        env.readGate.countDown();
        assertEquals(slow, env.awaitDone(slowResponse).taskId());
    }

    // ---- 4.6: the types of the shared input queue

    @Test
    void aNewTaskAndATerminateInTheSharedInputQueueAreNeitherLoggedNorDeletedAsMessagesThatFailToDecode() {
        env.prepareQueues();
        env.playWorker();
        UUID id = env.uploadInput("http://x/a.png\n");
        env.sqs.setClock(Clock.fixed(ManagerTestEnvironment.LAUNCH.plusSeconds(10), ZoneOffset.UTC));
        String response = env.sendNewTask(id);
        env.queues.send(env.inputQueue, new Terminate(UUID.randomUUID()));
        running = env.new Running(2);

        Done done = env.awaitDone(response);

        assertEquals(id, done.taskId());
        assertEquals(0, running.await(), "the terminate was handled by its own rule: a shutdown after the launch");
        assertFalse(env.log.all().contains("failed to decode"), env.log.all());
    }

    @Test
    void aDoneMessageInTheSharedInputQueueIsLoggedAndDeletedAsOneThatFailsToDecode() {
        start(2);

        env.queues.send(env.inputQueue, new Done(UUID.randomUUID(), new S3Location("b", "k")));

        waitUntil(() -> env.sqs.messageCount(env.inputQueue) == 0);
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("failed to decode") && l.contains("input")), env.log.errors.toString());
        assertFalse(running.ended());
    }

    // ---- 4.7: the results thread and the record job

    @Test
    void aResultIsRecordedAndItsMessageDeleted() {
        start(2);
        Started task = startTask("http://x/a.png\nhttp://x/b.png\n", 2);

        sendResult(task.imageTasks().get(0));
        waitUntil(() -> env.sqs.messageCount(env.resultsQueue) == 0);
        assertEquals(0, env.sqs.messageCount(task.responseQueue()), "the task still waits for line 2");

        sendResult(task.imageTasks().get(1));
        assertEquals(List.of(1, 2), numbers(summaryLines(env.awaitDone(task.responseQueue()))));
    }

    @Test
    void aDuplicateResultReplacesTheFirstOne() {
        start(2);
        Started task = startTask("http://x/a.png\nhttp://x/b.png\n", 2);
        ImageTask first = task.imageTasks().get(0);

        env.queues.send(env.resultsQueue, OcrResult.error(task.id(), 1, first.link(), "first attempt"));
        env.queues.send(env.resultsQueue, ManagerTestEnvironment.resultFor(first));
        sendResult(task.imageTasks().get(1));

        List<SummaryLine> lines = summaryLines(env.awaitDone(task.responseQueue()));
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).success(), "the second result for line 1 is the one in the summary file");
    }

    @Test
    void aResultOfATaskThatIsNotActiveIsAWarningAndIsDeletedAndNoSummaryIsWritten() {
        start(2);
        UUID unknown = UUID.randomUUID();

        env.queues.send(env.resultsQueue, OcrResult.error(unknown, 1, "http://x/a.png", "HTTP 404"));

        waitUntil(() -> env.sqs.messageCount(env.resultsQueue) == 0);
        assertTrue(env.log.warnings.stream().anyMatch(l -> l.contains(unknown.toString()) && l.contains("matches no active task")),
                env.log.warnings.toString());
        assertTrue(env.s3.keys(ManagerTestEnvironment.BUCKET).stream().noneMatch(k -> k.contains(unknown.toString())));
    }

    @Test
    void aResultForALineTheTaskDoesNotHaveIsAnErrorIsDeletedAndTheTaskStillWaitsForItsOwnLines() {
        start(2);
        Started task = startTask("http://x/a.png\nhttp://x/b.png\nhttp://x/c.png\n", 3);

        env.queues.send(env.resultsQueue, OcrResult.error(task.id(), 9, "http://x/z.png", "HTTP 404"));
        waitUntil(() -> env.sqs.messageCount(env.resultsQueue) == 0);
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("line 9") && l.contains("does not have")), env.log.errors.toString());
        assertEquals(0, env.sqs.messageCount(task.responseQueue()));

        task.imageTasks().forEach(this::sendResult);
        assertEquals(List.of(1, 2, 3), numbers(summaryLines(env.awaitDone(task.responseQueue()))));
    }

    // ---- 4.8: finishing a task

    @Test
    void resultsInTheOrder3_1_2GiveTheSummaryFileInLineOrderWithItsKeyContentTypeAndLineBreaks() {
        start(2);
        Started task = startTask("http://x/a.png\nhttp://x/b.png\nhttp://x/c.png\n", 3);

        sendResult(task.imageTasks().get(2));
        sendResult(task.imageTasks().get(0));
        sendResult(task.imageTasks().get(1));
        Done done = env.awaitDone(task.responseQueue());

        String key = "tasks/" + task.id() + "/summary.jsonl";
        assertEquals(new S3Location(ManagerTestEnvironment.BUCKET, key), done.summaryFile());
        assertEquals(List.of(1, 2, 3), numbers(summaryLines(done)));
        assertTrue(env.summaryText(done).endsWith("\n"));
        assertEquals(3, env.summaryText(done).split("\n").length);
        synchronized (env.s3) {
            var put = env.s3.putRequests.stream().filter(r -> r.key().equals(key)).findFirst().orElseThrow();
            assertEquals("text/plain; charset=utf-8", put.contentType());
        }
    }

    @Test
    void aFailedImageIsAnErrorLineWithTheLinkOfItsResult() {
        start(2);
        Started task = startTask("http://x/a.png\nhttp://x/bad.png\n", 2);

        task.imageTasks().forEach(this::sendResult);

        List<SummaryLine> lines = summaryLines(env.awaitDone(task.responseQueue()));
        assertTrue(lines.get(0).success());
        assertFalse(lines.get(1).success());
        assertEquals("HTTP 404", lines.get(1).errorDescription());
        assertEquals("http://x/bad.png", lines.get(1).link());
    }

    @Test
    void noSummaryFileExistsBeforeTheLastResult() {
        start(2);
        Started task = startTask("http://x/a.png\nhttp://x/b.png\n", 2);

        sendResult(task.imageTasks().get(0));
        waitUntil(() -> env.sqs.messageCount(env.resultsQueue) == 0);
        ManagerTestEnvironment.pause(100);

        assertTrue(env.s3.keys(ManagerTestEnvironment.BUCKET).stream().noneMatch(k -> k.endsWith("summary.jsonl")));
    }

    @Test
    void theDoneMessageIsSentBeforeTheTaskMessageIsDeleted() {
        start(2);
        Started task = startTask("http://x/a.png\n", 1);
        String deleteOfTheTask = "deleteMessage:" + env.names.input();

        sendResult(task.imageTasks().get(0));
        env.awaitDone(task.responseQueue());
        waitUntil(() -> env.callLog.lastIndexOf(deleteOfTheTask) >= 0);

        int doneSent = env.callLog.firstIndexOf("sendMessage:" + env.names.response(task.id()));
        assertTrue(doneSent >= 0);
        assertTrue(env.callLog.lastIndexOf(deleteOfTheTask) > doneSent, env.callLog.calls.toString());
    }

    @Test
    void theLastTwoResultsOfManyTasksArriveTogetherAndEachTaskGetsOneSummaryFileAndOneDoneMessage() {
        env.prepareQueues();
        env.playWorker();
        running = env.new Running(4);
        List<UUID> ids = new ArrayList<>();
        List<String> responses = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            UUID id = env.uploadInput("http://x/a.png\nhttp://x/b.png\n");
            ids.add(id);
            responses.add(env.sendNewTask(id));
        }

        for (String response : responses) {
            waitUntil(() -> env.sqs.messageCount(response) >= 1);
        }
        ManagerTestEnvironment.pause(200);

        for (int i = 0; i < ids.size(); i++) {
            assertEquals(1, env.sqs.messageCount(responses.get(i)), "one done message for task " + ids.get(i));
            String key = "tasks/" + ids.get(i) + "/summary.jsonl";
            synchronized (env.s3) {
                assertEquals(1, env.s3.putRequests.stream().filter(r -> r.key().equals(key)).count(), "one summary file for " + ids.get(i));
            }
        }
    }

    @Test
    void twoTasksWithInterleavedResultsBothFinishWithTheirOwnLines() {
        start(2);
        Started a = startTask("http://x/a1.png\nhttp://x/a2.png\n", 2);
        Started b = startTask("http://x/b1.png\nhttp://x/b2.png\nhttp://x/b3.png\n", 3);

        sendResult(b.imageTasks().get(0));
        sendResult(a.imageTasks().get(1));
        sendResult(b.imageTasks().get(2));
        sendResult(a.imageTasks().get(0));
        sendResult(b.imageTasks().get(1));

        assertEquals(List.of("http://x/a1.png", "http://x/a2.png"),
                summaryLines(env.awaitDone(a.responseQueue())).stream().map(SummaryLine::link).toList());
        assertEquals(List.of("http://x/b1.png", "http://x/b2.png", "http://x/b3.png"),
                summaryLines(env.awaitDone(b.responseQueue())).stream().map(SummaryLine::link).toList());
    }

    @Test
    void anInputFileWithNoLinksGivesAnEmptySummaryFileAndADoneMessageAtOnce() {
        start(2);
        UUID id = env.uploadInput("\n  \n\t\n");

        Done done = env.awaitDone(env.sendNewTask(id));

        assertEquals(0, env.s3.bytes(done.summaryFile().bucket(), done.summaryFile().key()).length);
        assertEquals(0, env.sqs.messageCount(env.workerQueue), "no image task");
        waitUntil(() -> env.sqs.messageCount(env.inputQueue) == 0);
    }

    @Test
    void anEmptyInputFileIsTheSame() {
        start(2);
        Done done = env.awaitDone(env.sendNewTask(env.uploadInput(new byte[0])));
        assertEquals(0, env.s3.bytes(done.summaryFile().bucket(), done.summaryFile().key()).length);
    }

    @Test
    void anInputFileOfOnlyInvalidLinesGivesASummaryFileOfErrorLinesAtOnce() {
        start(2);
        UUID id = env.uploadInput(new byte[] {'a', (byte) 0xFF, '\n'});

        Done done = env.awaitDone(env.sendNewTask(id));

        List<SummaryLine> lines = summaryLines(done);
        assertEquals(1, lines.size());
        assertFalse(lines.get(0).success());
        assertEquals("the line is not valid UTF-8", lines.get(0).errorDescription());
        assertEquals("a\\xFF", lines.get(0).link());
        assertEquals(0, env.sqs.messageCount(env.workerQueue));
    }

    @Test
    void anInvalidLineBetweenTwoLinksIsAnErrorLineInItsPlaceAndTheLinksGetImageTasks() {
        start(2);
        java.io.ByteArrayOutputStream file = new java.io.ByteArrayOutputStream();
        file.writeBytes("http://x/1\n".getBytes(StandardCharsets.UTF_8));
        file.writeBytes(new byte[] {(byte) 0xC3, '\n'});
        file.writeBytes("http://x/3\n".getBytes(StandardCharsets.UTF_8));
        UUID id = env.uploadInput(file.toByteArray());
        String response = env.sendNewTask(id);
        waitUntil(() -> env.sqs.messageCount(env.workerQueue) == 2);
        List<ImageTask> tasks = env.takeImageTasks();
        assertEquals(List.of(1, 3), tasks.stream().map(ImageTask::lineNumber).toList());

        tasks.forEach(this::sendResult);

        List<SummaryLine> lines = summaryLines(env.awaitDone(response));
        assertEquals(List.of(1, 2, 3), numbers(lines));
        assertFalse(lines.get(1).success());
        assertEquals("\\xC3", lines.get(1).link());
    }

    // ---- 4.9: a response queue that no longer exists

    @Test
    void aMissingResponseQueueDeletesTheTaskFolderAndTheTaskMessageAndTheManagerGoesOn() {
        start(2);
        Started first = startTask("http://x/a.png\n", 1);
        env.s3.put(ManagerTestEnvironment.BUCKET, "tasks/" + first.id() + "/texts/1.txt", new byte[] {'x'});
        env.sqs.deleteQueue(r -> r.queueUrl(first.responseQueue())); // the client was answered by another manager

        sendResult(first.imageTasks().get(0));

        waitUntil(() -> env.s3.keys(ManagerTestEnvironment.BUCKET).stream().noneMatch(k -> k.startsWith("tasks/" + first.id() + "/")));
        waitUntil(() -> env.sqs.messageCount(env.inputQueue) == 0);
        assertFalse(running.ended(), "a missing response queue never stops the manager");

        Started second = startTask("http://x/b.png\n", 1);
        sendResult(second.imageTasks().get(0));
        assertEquals(second.id(), env.awaitDone(second.responseQueue()).taskId());
        assertFalse(running.ended());
    }

    // ---- 4.10: the extension of the task messages

    @Test
    void anActiveTaskMessageIsExtendedTo60SecondsInEachRoundAndNotAfterItsDelete() {
        env.extendInterval = Duration.ofMillis(30);
        start(2);
        Started task = startTask("http://x/a.png\n", 1);

        waitUntil(() -> extensionsOfTheInputQueue().size() >= 3);
        assertTrue(extensionsOfTheInputQueue().stream().allMatch(r -> r.visibilityTimeout() == 60));

        sendResult(task.imageTasks().get(0));
        env.awaitDone(task.responseQueue());
        waitUntil(() -> env.sqs.messageCount(env.inputQueue) == 0);
        ManagerTestEnvironment.pause(100);
        int after = extensionsOfTheInputQueue().size();
        ManagerTestEnvironment.pause(150);
        assertEquals(after, extensionsOfTheInputQueue().size(), "no extension after the delete");
    }

    @Test
    void anExtensionThatFailsOnAReceiptHandleIsLoggedAndDoesNotStopTheManager() {
        env.extendInterval = Duration.ofMillis(30);
        env.sqs.failNext("changeMessageVisibility", AwsFailures.withCode("ReceiptHandleIsInvalid"));
        start(2);
        Started task = startTask("http://x/a.png\n", 1);

        waitUntil(() -> env.log.warnings.stream().anyMatch(l -> l.contains("already deleted") || l.contains("no longer")));
        assertFalse(running.ended());

        sendResult(task.imageTasks().get(0));
        assertEquals(task.id(), env.awaitDone(task.responseQueue()).taskId());
    }

    // ---- 4.11: failed calls

    @Test
    void aFailedReceiveIsLoggedAndTheManagerPauses20SecondsAndGoesOn() {
        env.sqs.failNext("receiveMessage", AwsFailures.network());
        start(2);

        waitUntil(() -> !env.pauses.isEmpty());

        assertEquals(Duration.ofSeconds(20), env.pauses.get(0));
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("SdkClientException")), env.log.errors.toString());
        Started task = startTask("http://x/a.png\n", 1);
        sendResult(task.imageTasks().get(0));
        assertEquals(task.id(), env.awaitDone(task.responseQueue()).taskId());
    }

    @Test
    void aFailedImageTaskSendGivesTheTaskUpReleasesItsMessageAndTheTaskIsSplitAgain() {
        env.prepareQueues();
        UUID id = env.uploadInput("http://x/a.png\nhttp://x/b.png\nhttp://x/c.png\n");
        // Calls of sendMessage: the test's new task (1), the image tasks of lines 1 and 2 (2, 3); the one of line 3 fails.
        env.sqs.failAfter("sendMessage", 3, AwsFailures.network());
        running = env.new Running(2);
        String response = env.sendNewTask(id);

        waitUntil(() -> env.log.errors.stream().anyMatch(l -> l.contains("given up")));
        waitUntil(() -> {
            synchronized (env.sqs) {
                return env.sqs.visibilityRequests.stream().anyMatch(r -> r.queueUrl().equals(env.inputQueue) && r.visibilityTimeout() == 0);
            }
        }); // the task message is released

        // The released message is received again and the task is split again: its three image tasks follow the two sent before.
        waitUntil(() -> env.sqs.messageCount(env.workerQueue) >= 5);
        List<ImageTask> all = env.takeImageTasks();
        env.queues.send(env.resultsQueue, ManagerTestEnvironment.resultFor(all.get(all.size() - 3)));
        env.queues.send(env.resultsQueue, ManagerTestEnvironment.resultFor(all.get(all.size() - 2)));
        env.queues.send(env.resultsQueue, ManagerTestEnvironment.resultFor(all.get(all.size() - 1)));
        assertEquals(List.of(1, 2, 3), numbers(summaryLines(env.awaitDone(response))));
    }

    @Test
    void aFailedDoneSendIsTriedAgainLaterWhileTheTaskMessageIsStillExtended() {
        env.extendInterval = Duration.ofMillis(30);
        env.retryDelay = Duration.ofMillis(400);
        start(2);
        Started task = startTask("http://x/a.png\nhttp://x/b.png\n", 2);
        // The test sends two results (two calls); the call after them is the manager's done message, which fails once.
        env.sqs.failAfter("sendMessage", 2, AwsFailures.network());
        task.imageTasks().forEach(this::sendResult);

        waitUntil(() -> env.log.warnings.stream().anyMatch(l -> l.contains("sending the done message failed")));
        int extensionsAtTheFailure = extensionsOfTheInputQueue().size();

        Done done = env.awaitDone(task.responseQueue());

        assertEquals(task.id(), done.taskId());
        assertTrue(extensionsOfTheInputQueue().size() >= extensionsAtTheFailure + 3, "the task message is still extended while the retry waits");
    }

    @Test
    void aReceiptHandleErrorOnTheDeleteOfTheTaskMessageDoesNotStopTheManager() {
        start(2);
        Started task = startTask("http://x/a.png\nhttp://x/b.png\n", 2);
        // The manager deletes the two results (two calls), then the task message: that delete fails.
        env.sqs.failAfter("deleteMessage", 2, AwsFailures.withCode("ReceiptHandleIsInvalid"));

        task.imageTasks().forEach(this::sendResult);

        waitUntil(() -> env.log.warnings.stream().anyMatch(l -> l.contains("deleting the message of task") && l.contains("harmless race")));
        assertFalse(running.ended());
        assertEquals(task.id(), env.awaitDone(task.responseQueue()).taskId());
    }

    @Test
    void aMissingResultsQueueStopsTheManagerWithStatus1AndOneMessageAndNoTaskMessageIsDeleted() {
        start(2);
        waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("started at")));

        env.sqs.deleteQueue(r -> r.queueUrl(env.resultsQueue));

        assertEquals(1, running.await());
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("the manager stops") && l.contains("the results queue does not exist")),
                env.log.errors.toString());
        assertTrue(deletesOfTheInputQueue().isEmpty());
    }

    @Test
    void aMissingSharedInputQueueStopsTheManagerWithStatus1() {
        start(2);
        waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("started at")));

        env.sqs.deleteQueue(r -> r.queueUrl(env.inputQueue));

        assertEquals(1, running.await());
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("the manager stops") && l.contains("the shared input queue does not exist")),
                env.log.errors.toString());
    }

    @Test
    void expiredCredentialsStopTheManagerWithStatus1() {
        env.sqs.failNext("receiveMessage", AwsFailures.withCode("ExpiredToken"));

        start(2);

        assertEquals(1, running.await());
        assertTrue(env.log.errors.stream().anyMatch(l -> l.contains("credentials have expired")), env.log.errors.toString());
    }

    // ---- 4.12: an input file that cannot be read

    @Test
    void aKeyThatDoesNotExistEndsTheTaskAtOnceWithADoneMessageThatCarriesTheError() {
        start(2);
        UUID id = UUID.randomUUID(); // no input file was uploaded

        Done done = env.awaitDone(env.sendNewTask(id));

        assertNull(done.summaryFile());
        assertEquals("input file not found: " + ManagerTestEnvironment.BUCKET + "/tasks/" + id + "/input.txt", done.errorDescription());
        assertEquals(0, env.sqs.messageCount(env.workerQueue));
        waitUntil(() -> env.sqs.messageCount(env.inputQueue) == 0);
        assertTrue(env.s3.keys(ManagerTestEnvironment.BUCKET).stream().noneMatch(k -> k.endsWith("summary.jsonl")));
    }

    @Test
    void aReadThatKeepsFailingReleasesTheMessageThreeTimesAndTheFourthReceiveEndsTheTaskWithTheError() {
        env.readFailure = software.amazon.awssdk.core.exception.SdkClientException.create("network down");
        start(2);
        UUID id = env.uploadInput("http://x/a.png\n");

        Done done = env.awaitDone(env.sendNewTask(id));

        assertNull(done.summaryFile());
        assertEquals("input file could not be read after 3 attempts: SdkClientException", done.errorDescription());
        long releases;
        synchronized (env.sqs) {
            releases = env.sqs.visibilityRequests.stream().filter(r -> r.visibilityTimeout() == 0).count();
        }
        assertEquals(3, releases, "the receives 1, 2 and 3 release the message");
        assertEquals(0, env.sqs.messageCount(env.workerQueue));
    }

    @Test
    void aReadThatFailsOnceIsReleasedWithNoDoneMessageAndTheTaskThenSucceeds() {
        env.prepareQueues();
        env.playWorker();
        env.s3.failNext("getObject", AwsFailures.network());
        running = env.new Running(2);
        UUID id = env.uploadInput("http://x/a.png\n");

        Done done = env.awaitDone(env.sendNewTask(id));

        assertNull(done.errorDescription());
        assertEquals(List.of(1), numbers(summaryLines(done)));
        assertTrue(env.log.warnings.stream().anyMatch(l -> l.contains("released") && l.contains("receive 1")), env.log.warnings.toString());
    }

    @Test
    void aMissingResponseQueueWhenTheInputFileIsMissingDeletesTheFolderAndTheMessageAndTheManagerGoesOn() {
        start(2);
        UUID id = UUID.randomUUID();
        env.s3.put(ManagerTestEnvironment.BUCKET, "tasks/" + id + "/leftover.txt", new byte[] {'x'});
        String response = env.queues.createResponseQueue(env.names, id);
        env.sqs.deleteQueue(r -> r.queueUrl(response));
        env.queues.send(env.inputQueue, new dsp.ocr.common.NewTask(id, env.inputOf(id), response, 5, 1));

        waitUntil(() -> env.s3.keys(ManagerTestEnvironment.BUCKET).stream().noneMatch(k -> k.startsWith("tasks/" + id + "/")));
        waitUntil(() -> env.sqs.messageCount(env.inputQueue) == 0);
        assertFalse(running.ended());
    }

    // ---- 4.13: terminate and the shutdown

    @Test
    void aTerminateSentBeforeTheLaunchIsDeletedAndIgnoredAndALaterNewTaskIsStillReceived() {
        start(2);
        env.sqs.setClock(Clock.fixed(ManagerTestEnvironment.LAUNCH.minusSeconds(1), ZoneOffset.UTC));

        env.queues.send(env.inputQueue, new Terminate(UUID.randomUUID()));

        waitUntil(() -> env.sqs.messageCount(env.inputQueue) == 0);
        assertTrue(env.log.infos.stream().anyMatch(l -> l.contains("deleted and ignored")), env.log.infos.toString());
        assertFalse(running.ended());
        Started task = startTask("http://x/a.png\n", 1);
        sendResult(task.imageTasks().get(0));
        assertEquals(task.id(), env.awaitDone(task.responseQueue()).taskId());
    }

    @Test
    void aTerminateSentAtTheLaunchTimeItselfStartsTheShutdown() {
        start(2);
        env.sqs.setClock(Clock.fixed(ManagerTestEnvironment.LAUNCH, ZoneOffset.UTC));

        env.queues.send(env.inputQueue, new Terminate(UUID.randomUUID()));

        assertEquals(0, running.await());
    }

    @Test
    void aTerminateSentAfterTheLaunchWithNoActiveTaskEndsTheManagerWithStatus0AtOnceAndDeletesItsQueues() {
        start(2);

        assertEquals(0, running.terminate());

        assertFalse(env.sqs.queueExists(env.workerQueue), "the worker queue is deleted");
        assertFalse(env.sqs.queueExists(env.resultsQueue), "the results queue is deleted");
        assertTrue(env.sqs.queueExists(env.inputQueue), "the shared input queue is never deleted by a manager");
        assertEquals(0, env.sqs.messageCount(env.inputQueue), "the terminate message is deleted after the shutdown started");
    }

    @Test
    void aTerminateWithAnActiveTaskReceivesNoNewTaskFinishesTheActiveOneAndThenEndsWithStatus0() {
        start(2);
        Started task = startTask("http://x/a.png\n", 1);
        env.sqs.setClock(Clock.fixed(ManagerTestEnvironment.LAUNCH.plusSeconds(10), ZoneOffset.UTC));
        env.queues.send(env.inputQueue, new Terminate(UUID.randomUUID()));
        waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("the manager shuts down")));

        // A new task during the shutdown stays in the queue.
        UUID late = env.uploadInput("http://x/late.png\n");
        env.sendNewTask(late);
        long receives = inputReceives();
        ManagerTestEnvironment.pause(150);
        assertEquals(receives, inputReceives(), "no receive from the shared input queue during the shutdown");
        assertFalse(running.ended(), "the manager waits for the task it has");

        sendResult(task.imageTasks().get(0));
        assertEquals(task.id(), env.awaitDone(task.responseQueue()).taskId());
        assertEquals(0, running.await());
        assertEquals(1, env.sqs.messageCount(env.inputQueue), "only the late new task is left in the shared input queue");
        assertFalse(env.sqs.queueExists(env.workerQueue));
        assertFalse(env.sqs.queueExists(env.resultsQueue));
    }

    @Test
    void theStopOfAFailureThatWillNotChangeDuringTheShutdownEndsTheManagerWithStatus1() {
        start(2);
        startTask("http://x/a.png\n", 1);
        env.sqs.setClock(Clock.fixed(ManagerTestEnvironment.LAUNCH.plusSeconds(10), ZoneOffset.UTC));
        env.queues.send(env.inputQueue, new Terminate(UUID.randomUUID()));
        waitUntil(() -> env.log.infos.stream().anyMatch(l -> l.contains("the manager shuts down")));

        env.sqs.deleteQueue(r -> r.queueUrl(env.resultsQueue));

        assertEquals(1, running.await());
    }
}
