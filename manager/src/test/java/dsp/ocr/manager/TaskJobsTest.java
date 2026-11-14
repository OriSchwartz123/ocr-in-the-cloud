package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import dsp.ocr.common.Extender;
import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.InputFile;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.RecordingLog;
import dsp.ocr.common.Storage;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** One send job of a task (manager-core, task 4.5; design D6): exactly 50 links, then the next job is handed over. */
class TaskJobsTest {
    private final FakeSqs sqs = new FakeSqs();
    private final Queues queues = new Queues(sqs);
    private final RecordingLog log = new RecordingLog();
    private final ManagerStop stop = new ManagerStop();
    private final Tasks tasks = new Tasks(2);
    private final TaskActors actors = new TaskActors(1, log, failure -> { });
    private final Extender extender = Extender.withoutLimit(queues, stop, log, Duration.ofSeconds(60), 60);
    private final String workerQueue = queues.createWorkerQueue(new QueueNames("t").worker(UUID.randomUUID()));
    private final String inputQueue = queues.createInputQueue(new QueueNames("t"));
    private final TaskJobs jobs = new TaskJobs(queues, new Storage(new FakeS3()), "bucket", inputQueue, workerQueue,
            "unused-results-queue", tasks, actors, extender, stop, log, Duration.ofMillis(10));

    @AfterEach
    void tearDown() {
        actors.close();
        extender.close();
    }

    @Test
    void oneSendJobSendsAtMost50ImageTasksAndTheNextJobStartsWhereItStopped() {
        actors.close(); // the next job that a send job hands over is dropped, so each call below is exactly one job
        UUID id = UUID.randomUUID();
        Task task = new Task(id, "https://response", "handle");
        for (int line = 1; line <= 120; line++) {
            task.toSend.add(new InputFile.Line(line, "http://x/" + line + ".png", true));
            task.linkLines.add(line);
            task.awaiting.add(line);
        }
        tasks.add(task);

        jobs.sendNext(id);
        assertEquals(TaskJobs.LINKS_PER_SEND_JOB, sqs.messageCount(workerQueue));
        assertEquals(70, task.toSend.size());
        assertEquals(51, task.toSend.peek().lineNumber());

        jobs.sendNext(id);
        assertEquals(2 * TaskJobs.LINKS_PER_SEND_JOB, sqs.messageCount(workerQueue));

        jobs.sendNext(id);
        assertEquals(120, sqs.messageCount(workerQueue), "the last job sends the 20 that are left");
        assertEquals(0, task.toSend.size());
        assertSame(task, tasks.get(id), "the task still waits for its results");
    }

    // ---- ec2-deployment, task 4.5 (0003, design D8): the scaling is asked for when a new task has been split

    private TaskJobs jobsWithHook(java.util.concurrent.atomic.AtomicInteger asked) {
        return new TaskJobs(queues, new Storage(new FakeS3()), "bucket", inputQueue, workerQueue, "unused-results-queue", tasks,
                actors, extender, stop, log, Duration.ofMillis(10), asked::incrementAndGet);
    }

    private static Task taskWithLines(UUID id, int count) {
        Task task = new Task(id, "https://response", "handle");
        for (int line = 1; line <= count; line++) {
            task.toSend.add(new InputFile.Line(line, "http://x/" + line + ".png", true));
            task.linkLines.add(line);
            task.awaiting.add(line);
        }
        return task;
    }

    @Test
    void theScalingIsAskedForOnceWhenTheLastImageTasksOfATaskAreSent() {
        actors.close();
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        TaskJobs jobs = jobsWithHook(asked);
        UUID id = UUID.randomUUID();
        tasks.add(taskWithLines(id, 120));
        jobs.sendNext(id);
        jobs.sendNext(id);
        assertEquals(0, asked.get(), "the split of the task is not over");
        jobs.sendNext(id);
        assertEquals(1, asked.get());
    }

    @Test
    void aSendJobOfATaskThatWasGivenUpDoesNotAskForTheScaling() {
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        jobsWithHook(asked).sendNext(UUID.randomUUID());
        assertEquals(0, asked.get());
    }

    @Test
    void aFailedSendDoesNotAskForTheScaling() {
        actors.close();
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        TaskJobs jobs = jobsWithHook(asked);
        UUID id = UUID.randomUUID();
        tasks.add(taskWithLines(id, 3));
        sqs.failNext("sendMessage", software.amazon.awssdk.core.exception.SdkClientException.create("no route"));
        jobs.sendNext(id);
        assertEquals(0, asked.get());
    }

    @Test
    void aSendJobOfATaskThatWasGivenUpDoesNothing() {
        jobs.sendNext(UUID.randomUUID());

        assertEquals(0, sqs.messageCount(workerQueue));
    }
}
