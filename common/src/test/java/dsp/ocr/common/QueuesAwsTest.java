package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;

/**
 * Against the real SQS (design D10), only with {@code mvnw -Paws-tests verify}. Every queue has the prefix of the run
 * and is deleted by {@link AwsTestRun#close()}.
 */
@Tag("aws")
class QueuesAwsTest {
    private static final UUID TASK = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final Done DONE = new Done(TASK, new S3Location("bucket", "tasks/" + TASK + "/summary.txt"));

    private AwsTestRun run;
    private Queues queues;

    @BeforeEach
    void setUp() {
        run = AwsTestRun.create();
        queues = run.queues();
    }

    @AfterEach
    void tearDown() {
        run.close();
    }

    private String attribute(String url, QueueAttributeName name) {
        return run.sqs().getQueueAttributes(r -> r.queueUrl(url).attributeNames(name)).attributes().get(name);
    }

    @Test
    void inputQueueHasTimeout60AndResponseQueueHas30() {
        String first = run.createInputQueue();
        String second = run.createInputQueue();
        assertEquals(first, second);
        assertEquals("60", attribute(first, QueueAttributeName.VISIBILITY_TIMEOUT));
        String response = run.createResponseQueue(TASK);
        assertEquals("30", attribute(response, QueueAttributeName.VISIBILITY_TIMEOUT));
    }

    /** worker-loop, 3.3: the worker queue of 0001 has 60 seconds, a queue from createQueue the default 30. */
    @Test
    void workerQueueHasTimeout60AndAQueueFromCreateQueueHas30() {
        String worker = run.createWorkerQueue();
        String results = run.createResultsQueue();
        assertEquals("60", attribute(worker, QueueAttributeName.VISIBILITY_TIMEOUT));
        assertEquals("30", attribute(results, QueueAttributeName.VISIBILITY_TIMEOUT));
        assertEquals(worker, run.createWorkerQueue());
        assertEquals(results, run.createResultsQueue());
    }

    /** Design D10: a missing queue gives QueueDoesNotExistException on getQueueUrl too, so the lookup answers empty. */
    @Test
    void findQueueUrlGivesTheUrlOfAnExistingQueueAndEmptyForAMissingOne() {
        String created = run.createInputQueue();
        assertEquals(java.util.Optional.of(created), queues.findQueueUrl(run.names().input()));
        assertEquals(java.util.Optional.empty(), queues.findQueueUrl(run.names().response(TASK)));
    }

    @Test
    void sendThenReceiveGivesAnEqualMessageWithCountOneAndReleaseRaisesItToTwo() {
        String url = run.createResponseQueue(TASK);
        queues.send(url, DONE);   // sent at once after the create: shows whether a new queue is not ready for a moment
        Received first = queues.receive(url, Done.class).orElseThrow();
        assertEquals(DONE, first.message());
        assertEquals(1, first.receiveCount());
        queues.release(url, first.receiptHandle());
        Received second = queues.receive(url, Done.class).orElseThrow();
        assertEquals(DONE, second.message());
        assertEquals(2, second.receiveCount());
        queues.delete(url, second.receiptHandle());
    }

    @Test
    void emptyReceiveTakesAboutTwentySeconds() {
        String url = run.createResponseQueue(TASK);
        Instant start = Instant.now();
        assertTrue(queues.receive(url, Done.class).isEmpty());
        long seconds = Duration.between(start, Instant.now()).toSeconds();
        System.out.println("QueuesAwsTest: empty receive took " + seconds + " seconds");
        assertTrue(seconds >= 18 && seconds <= 25, "took " + seconds);
    }

    @Test
    void anExtensionKeepsTheMessageHiddenPastTheFirstTimeout() throws Exception {
        String url = run.createResponseQueue(TASK);
        queues.send(url, DONE);
        Received first = queues.receive(url, Done.class).orElseThrow();
        queues.setVisibility(url, first.receiptHandle(), 60);
        Thread.sleep(32_000);   // past the default 30 seconds
        assertTrue(queues.receive(url, Done.class).isEmpty());   // this poll ends at about 52 seconds
        queues.delete(url, first.receiptHandle());
    }

    @Test
    void aBodyThatIsNotAMessageIsDeletedOnItsFirstReceive() throws Exception {
        String url = run.createResponseQueue(TASK);
        run.sqs().sendMessage(r -> r.queueUrl(url).messageBody("hello"));
        assertTrue(queues.receive(url, Done.class).isEmpty());
        // Deleted, not only hidden: a hidden message would count as "not visible" for the next 30 seconds.
        for (int i = 0; i < 12; i++) {
            if ("0".equals(attribute(url, QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE))
                    && "0".equals(attribute(url, QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES))) {
                return;
            }
            Thread.sleep(5_000);
        }
        throw new AssertionError("the message of the body 'hello' is still in the queue");
    }

    /** Task 8.5: the receipt handle of the last receive still deletes the message after the visibility timeout. */
    @Test
    void deleteWorks35SecondsAfterTheReceivePastTheDefaultTimeoutOf30() throws Exception {
        String url = run.createResponseQueue(TASK);
        queues.send(url, DONE);
        Received received = queues.receive(url, Done.class).orElseThrow();
        Thread.sleep(35_000);
        queues.delete(url, received.receiptHandle());
        // If the delete did not really delete, the message would be visible again and this receive would get it.
        assertTrue(queues.receive(url, Done.class).isEmpty());
        System.out.println("QueuesAwsTest: delete 35 s after the receive worked, and the message did not come back");
    }

    /** Task 8.4: which exception a receive from a deleted queue throws, and how long after the delete. */
    @Test
    void receiveFromADeletedQueueThrowsQueueDoesNotExist() throws Exception {
        String url = run.createResponseQueue(TASK);
        queues.deleteQueue(url);
        Instant deleted = Instant.now();
        QueueDoesNotExistException error = assertThrows(QueueDoesNotExistException.class,
                () -> queues.receive(url, Done.class));
        System.out.println("QueuesAwsTest: receive from a deleted queue threw " + error.getClass().getSimpleName()
                + " code=" + error.awsErrorDetails().errorCode() + " status=" + error.statusCode() + " after "
                + Duration.between(deleted, Instant.now()).toMillis() + " ms");
        assertTrue(AwsErrors.isQueueMissing(error));
    }
    /**
     * manager-core, task 6.3: SQS returns the time at which it accepted a message (SentTimestamp, 0008). It is within a
     * few seconds of this computer's clock, and two messages sent one after the other have times in that order.
     */
    @Test
    void aReceivedMessageHasASendTimeNearTheComputersClockAndTwoMessagesAreInOrder() throws Exception {
        String url = run.createResponseQueue(TASK);
        UUID otherTask = UUID.randomUUID();
        Done second = new Done(otherTask, new S3Location("bucket", "tasks/" + otherTask + "/summary.txt"));
        Instant beforeFirst = Instant.now();
        queues.send(url, DONE);
        Instant afterFirst = Instant.now();
        Thread.sleep(1_100);
        queues.send(url, second);
        Instant afterSecond = Instant.now();

        Received a = queues.receive(url, Done.class).orElseThrow();
        Received b = queues.receive(url, Done.class).orElseThrow();
        Received first = ((Done) a.message()).taskId().equals(TASK) ? a : b;
        Received later = first == a ? b : a;

        System.out.println("QueuesAwsTest: send time of the first message " + first.sentTime() + " (computer: sent between "
                + beforeFirst + " and " + afterFirst + "), of the second " + later.sentTime() + " (computer: sent before "
                + afterSecond + ")");
        Duration tolerance = Duration.ofSeconds(10);
        assertTrue(first.sentTime().isAfter(beforeFirst.minus(tolerance)), first.sentTime().toString());
        assertTrue(later.sentTime().isBefore(afterSecond.plus(tolerance)), later.sentTime().toString());
        assertTrue(first.sentTime().isBefore(later.sentTime()), "the message sent first has the earlier time");
        assertTrue(Duration.between(first.sentTime(), later.sentTime()).toMillis() >= 1_000,
                "the times differ by about the 1.1 seconds between the two sends");
    }

    /** cleanup-script, 1.3: the listing by prefix finds the run's queues, and a delete of a queue that is gone is not an error. */
    @Test
    void urlsWithPrefixFindsTheRunsQueuesAndDeleteQueueIfExistsIgnoresAQueueThatIsGone() {
        String worker = run.createWorkerQueue();
        String results = run.createResultsQueue();
        java.util.List<String> found = queues.urlsWithPrefix(AwsTestRun.PREFIX + run.runId());
        assertTrue(found.containsAll(java.util.List.of(worker, results)), "found: " + found);
        assertEquals(2, found.size());
        queues.deleteQueueIfExists(worker);
        queues.deleteQueueIfExists(worker);   // SQS answers QueueDoesNotExist: no exception
    }
}
