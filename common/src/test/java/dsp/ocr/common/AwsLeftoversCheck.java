package dsp.ocr.common;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Bucket;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Finds the queues, buckets and objects that a test run left behind: everything whose name starts with
 * {@link AwsTestRun#PREFIX} (design D10). SQS can still list a queue for up to 60 seconds after it was deleted, so the
 * check repeats the listing every 10 seconds, for up to 90 seconds, before it fails.
 */
public final class AwsLeftoversCheck {
    /** Waits between two listings. A test gives one that records the pause and does not wait. */
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    static final Duration PAUSE = Duration.ofSeconds(10);
    static final int MAX_PAUSES = 9;   // 9 pauses of 10 seconds = 90 seconds

    private final SqsClient sqs;
    private final S3Client s3;
    private final Sleeper sleeper;

    AwsLeftoversCheck(SqsClient sqs, S3Client s3, Sleeper sleeper) {
        this.sqs = sqs;
        this.s3 = s3;
        this.sleeper = sleeper;
    }

    /** Passes when nothing is left; otherwise throws an AssertionError that lists what is left. */
    void check() throws InterruptedException {
        List<String> left = list();
        for (int pauses = 0; !left.isEmpty() && pauses < MAX_PAUSES; pauses++) {
            sleeper.sleep(PAUSE);
            left = list();
        }
        if (!left.isEmpty()) {
            throw new AssertionError("left over with the prefix " + AwsTestRun.PREFIX + " after "
                    + MAX_PAUSES * PAUSE.toSeconds() + " seconds; delete by hand:\n  " + String.join("\n  ", left));
        }
    }

    private List<String> list() {
        List<String> left = new ArrayList<>();
        for (String url : sqs.listQueues(r -> r.queueNamePrefix(AwsTestRun.PREFIX)).queueUrls()) {
            left.add("queue " + url);
        }
        for (Bucket bucket : s3.listBuckets().buckets()) {
            if (bucket.name().startsWith(AwsTestRun.PREFIX)) {
                left.add("bucket " + bucket.name());
                for (var page : s3.listObjectsV2Paginator(r -> r.bucket(bucket.name()))) {
                    for (S3Object object : page.contents()) {
                        left.add("object " + bucket.name() + "/" + object.key());
                    }
                }
            }
        }
        return left;
    }
}
