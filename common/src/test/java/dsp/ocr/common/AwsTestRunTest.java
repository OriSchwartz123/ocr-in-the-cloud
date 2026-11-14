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

    @Test
    void aQueueThatTheTestAlreadyDeletedIsNotAFailure() {
        try (AwsTestRun run = run()) {
            String url = run.createInputQueue();
            run.queues().deleteQueue(url);
        }
        assertTrue(sqs.queueUrls().isEmpty());
    }
}
