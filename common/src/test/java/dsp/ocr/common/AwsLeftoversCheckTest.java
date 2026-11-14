package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;

/** Task 7.2: the check, on the fakes, with a sleeper that records and does not wait. */
class AwsLeftoversCheckTest {
    private final FakeSqs sqs = new FakeSqs();
    private final FakeS3 s3 = new FakeS3();
    private final List<Duration> pauses = new ArrayList<>();

    private AwsLeftoversCheck check(AwsLeftoversCheck.Sleeper onSleep) {
        return new AwsLeftoversCheck(sqs, s3, d -> {
            pauses.add(d);
            onSleep.sleep(d);
        });
    }

    @Test
    void nothingWithThePrefixPassesAtOnce() {
        sqs.createQueue(CreateQueueRequest.builder().queueName("dsp-ocr-input").build());   // the system's queue
        s3.createBucket(CreateBucketRequest.builder().bucket("example-bucket").build());
        assertDoesNotThrow(() -> check(d -> { }).check());
        assertTrue(pauses.isEmpty());
    }

    @Test
    void aQueueThatDisappearsOnTheSecondListingPassesAfterOnePauseOfTenSeconds() throws Exception {
        String url = sqs.createQueue(CreateQueueRequest.builder().queueName("dsp-ocr-test-aaaa1111-input").build()).queueUrl();
        check(d -> sqs.deleteQueue(r -> r.queueUrl(url))).check();
        assertEquals(List.of(Duration.ofSeconds(10)), pauses);
    }

    @Test
    void aBucketWithObjectsThatStaysFailsAfter90SecondsAndListsIt() {
        s3.createBucket(CreateBucketRequest.builder().bucket("dsp-ocr-test-aaaa1111").build());
        s3.put("dsp-ocr-test-aaaa1111", "tasks/x/a.txt", new byte[] {1});
        AssertionError error = assertThrows(AssertionError.class, () -> check(d -> { }).check());
        assertEquals(9, pauses.size());
        assertTrue(error.getMessage().contains("bucket dsp-ocr-test-aaaa1111"), error.getMessage());
        assertTrue(error.getMessage().contains("object dsp-ocr-test-aaaa1111/tasks/x/a.txt"), error.getMessage());
    }
}
