package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Task 7.1: the harness of the AWS tests, on the fakes. */
class AwsTestRunTest {
    private final FakeSqs sqs = new FakeSqs();
    private final FakeS3 s3 = new FakeS3();

    private AwsTestRun run() {
        return new AwsTestRun("1a2b3c4d", "us-east-1", sqs, s3);
    }

    @Test
    void namesStartWithThePrefixAndTheRunId() {
        AwsTestRun run = run();
        assertEquals("dsp-ocr-test-1a2b3c4d", run.bucket());
        assertTrue(run.createInputQueue().endsWith("/dsp-ocr-test-1a2b3c4d-input"));
        assertEquals(8, AwsTestRun.newRunId().length());
    }

    @Test
    void aTestThatFailsAfterCreatingThingsLeavesNothing() {
        AssertionError thrown = assertThrows(AssertionError.class, () -> {
            try (AwsTestRun run = run()) {
                run.createInputQueue();
                run.createResponseQueue(UUID.randomUUID());
                run.createBucket();
                s3.put(run.bucket(), "tasks/x/a", new byte[] {1});
                throw new AssertionError("the test failed");
            }
        });
        assertEquals("the test failed", thrown.getMessage());
        assertEquals(0, thrown.getSuppressed().length);
        assertTrue(sqs.queueUrls().isEmpty());
        assertTrue(s3.bucketNames().isEmpty());
    }

    @Test
    void aFailedDeleteIsSuppressedAndDoesNotReplaceTheTestsException() {
        AssertionError testFailure = new AssertionError("the test failed");
        AssertionError thrown = assertThrows(AssertionError.class, () -> {
            try (AwsTestRun run = run()) {
                run.createInputQueue();
                run.createBucket();
                s3.failNext("deleteBucket", new IllegalStateException("cannot delete the bucket"));
                throw testFailure;
            }
        });
        assertSame(testFailure, thrown);
        assertEquals(1, thrown.getSuppressed().length);
        Throwable cleanup = thrown.getSuppressed()[0];
        assertTrue(cleanup.getSuppressed()[0].getMessage().contains("bucket dsp-ocr-test-1a2b3c4d"));
        // The other deletes still ran: the queue is gone, the bucket is still there (its delete failed).
        assertTrue(sqs.queueUrls().isEmpty());
        assertEquals(1, s3.bucketNames().size());
    }

    /** Task 10.1 of client-aws-wiring: what the code under test creates is deleted too, also when the test failed. */
    @Test
    void aQueueAndABucketCreatedByOtherCodeAreDeletedAlsoWhenTheTestFailed() {
        AssertionError thrown = assertThrows(AssertionError.class, () -> {
            try (AwsTestRun run = run()) {
                run.expectBucket();
                // "the client" creates them by its own calls, not through the run
                new Queues(sqs).createResponseQueue(run.names(), UUID.randomUUID());
                new Storage(s3).createBucketIfMissing(run.bucket(), "us-east-1");
                s3.put(run.bucket(), "tasks/x/a", new byte[] {1});
                new Queues(sqs).createInputQueue(new QueueNames("another-prefix"));
                throw new AssertionError("the test failed");
            }
        });
        assertEquals(0, thrown.getSuppressed().length);
        assertTrue(s3.bucketNames().isEmpty());
        // only the queue with another prefix is kept
        assertEquals(1, sqs.queueUrls().size());
        assertTrue(sqs.queueUrls().get(0).endsWith("/another-prefix-input"));
    }

    @Test
    void anExpectedBucketThatWasNeverCreatedIsNotAFailure() {
        try (AwsTestRun run = run()) {
            run.expectBucket();
        }
        assertTrue(s3.bucketNames().isEmpty());
    }

    @Test
    void aQueueThatTheTestAlreadyDeletedIsNotAFailure() {
        try (AwsTestRun run = run()) {
            String url = run.createInputQueue();
            run.queues().deleteQueue(url);
        }
        assertTrue(sqs.queueUrls().isEmpty());
    }
}
