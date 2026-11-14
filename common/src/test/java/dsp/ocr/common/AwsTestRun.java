package dsp.ocr.common;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * One run of the tests against AWS (design D10, P4). Every queue, bucket and object that a test creates through it has a
 * name that starts with {@link #PREFIX} and the run ID, and is deleted by {@link #close()}, also when the test failed.
 * It never touches the system's queues or bucket, and never prints a credential.
 *
 * <p>Use it in try-with-resources, or call {@code close()} from {@code @AfterEach}. If a delete fails, {@code close()}
 * still runs the others and then throws one exception with every failure as a suppressed exception; in
 * try-with-resources the Java language adds that exception to the test's own exception as a suppressed exception, so
 * the failure of the test itself is never hidden.
 */
public final class AwsTestRun implements AutoCloseable {
    /** The prefix of every resource of every run; the leftovers check looks for it. */
    public static final String PREFIX = "dsp-ocr-test-";

    private final String runId;
    private final String region;
    private final SqsClient sqs;
    private final S3Client s3;
    private final Queues queues;
    private final Storage storage;
    private final QueueNames names;
    private final List<Cleanup> created = new ArrayList<>();

    private interface Cleanup {
        String describe();

        void run() throws Exception;
    }

    /** The run against the real AWS: the region from the settings file, the credentials from the standard file. */
    public static AwsTestRun create() {
        String file = System.getProperty("settings.file");
        if (file == null || file.isEmpty()) {
            throw new IllegalStateException("system property settings.file is not set; run with -Paws-tests");
        }
        Settings settings = SettingsLoader.fromFile(Path.of(file));
        AwsTestRun run = new AwsTestRun(newRunId(), settings.awsRegion(),
                AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE),
                AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE));
        System.out.println("AwsTestRun: runId=" + run.runId + " region=" + run.region + " retryStrategy="
                + describeStrategy(run.sqs) + " (sqs), " + describeStrategy(run.s3) + " (s3)");
        return run;
    }

    /** For local tests, with fakes. */
    public AwsTestRun(String runId, String region, SqsClient sqs, S3Client s3) {
        this.runId = runId;
        this.region = region;
        this.sqs = sqs;
        this.s3 = s3;
        this.queues = new Queues(sqs);
        this.storage = new Storage(s3);
        this.names = new QueueNames(PREFIX + runId);
    }

    /** 8 hex characters of a random UUID (P4). */
    static String newRunId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private static String describeStrategy(SqsClient client) {
        return client.serviceClientConfiguration().overrideConfiguration().retryStrategy()
                .map(s -> s.getClass().getSimpleName() + " maxAttempts=" + s.maxAttempts()).orElse("none");
    }

    private static String describeStrategy(S3Client client) {
        return client.serviceClientConfiguration().overrideConfiguration().retryStrategy()
                .map(s -> s.getClass().getSimpleName() + " maxAttempts=" + s.maxAttempts()).orElse("none");
    }

    public String runId() {
        return runId;
    }

    public String region() {
        return region;
    }

    public String bucket() {
        return PREFIX + runId;
    }

    public QueueNames names() {
        return names;
    }

    public Queues queues() {
        return queues;
    }

    public Storage storage() {
        return storage;
    }

    public SqsClient sqs() {
        return sqs;
    }

    public S3Client s3() {
        return s3;
    }

    /** Creates the run's input queue (with its prefix) and records it for the cleanup. */
    public String createInputQueue() {
        String url = queues.createInputQueue(names);
        recordQueue(url);
        return url;
    }

    /** Creates the run's worker queue (visibility timeout 60 seconds) with the prefix of the run, and records it. */
    public String createWorkerQueue() {
        String url = queues.createWorkerQueue(names.prefix() + "-worker");
        recordQueue(url);
        return url;
    }

    /** Creates the run's results queue (default visibility timeout) with the prefix of the run, and records it. */
    public String createResultsQueue() {
        String url = queues.createQueue(names.prefix() + "-results");
        recordQueue(url);
        return url;
    }

    public String createResponseQueue(UUID taskId) {
        String url = queues.createResponseQueue(names, taskId);
        recordQueue(url);
        return url;
    }

    /** Creates the run's bucket in the region of the settings and records it, with its objects, for the cleanup. */
    public String createBucket() {
        storage.createBucketIfMissing(bucket(), region);
        expectBucket();
        return bucket();
    }

    /**
     * Records the run's bucket for the cleanup without creating it, so that the code under test creates it itself.
     * {@link #close()} deletes it with its objects, and does not fail if it was never created.
     */
    public void expectBucket() {
        String bucket = bucket();
        created.add(new Cleanup() {
            @Override
            public String describe() {
                return "bucket " + bucket;
            }

            @Override
            public void run() {
                try {
                    deleteAllObjects(bucket);
                    s3.deleteBucket(DeleteBucketRequest.builder().bucket(bucket).build());
                } catch (NoSuchBucketException e) {
                    // the code under test failed before it created the bucket
                }
            }
        });
    }

    private void recordQueue(String url) {
        created.add(new Cleanup() {
            @Override
            public String describe() {
                return "queue " + url;
            }

            @Override
            public void run() {
                try {
                    sqs.deleteQueue(r -> r.queueUrl(url));
                } catch (RuntimeException e) {
                    if (!AwsErrors.isQueueMissing(e)) {   // a test may have deleted its queue itself
                        throw e;
                    }
                }
            }
        });
    }

    private void deleteAllObjects(String bucket) {
        for (var page : s3.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(bucket).build())) {
            List<ObjectIdentifier> keys = new ArrayList<>();
            for (S3Object object : page.contents()) {
                keys.add(ObjectIdentifier.builder().key(object.key()).build());
            }
            if (!keys.isEmpty()) {
                s3.deleteObjects(DeleteObjectsRequest.builder().bucket(bucket)
                        .delete(Delete.builder().objects(keys).build()).build());
            }
        }
    }

    /** Deletes everything that the run created, last created first. Every delete runs, whatever the others did. */
    @Override
    public void close() {
        List<Cleanup> reversed = new ArrayList<>(created);
        Collections.reverse(reversed);
        created.clear();
        IllegalStateException failure = null;
        for (Cleanup cleanup : reversed) {
            try {
                cleanup.run();
            } catch (Exception e) {
                if (failure == null) {
                    failure = new IllegalStateException("cleanup of run " + runId + " failed; delete by hand what is "
                            + "left with the prefix " + names.prefix());
                }
                failure.addSuppressed(new IllegalStateException("could not delete " + cleanup.describe(), e));
            }
        }
        // Queues that the code under test created (the client's response queue): every queue with the run's prefix.
        try {
            for (String url : sqs.listQueues(r -> r.queueNamePrefix(names.prefix())).queueUrls()) {
                try {
                    sqs.deleteQueue(r -> r.queueUrl(url));
                } catch (RuntimeException e) {
                    if (!AwsErrors.isQueueMissing(e)) {
                        throw e;
                    }
                }
            }
        } catch (RuntimeException e) {
            if (failure == null) {
                failure = new IllegalStateException("cleanup of run " + runId + " failed; delete by hand what is "
                        + "left with the prefix " + names.prefix());
            }
            failure.addSuppressed(new IllegalStateException("could not delete the other queues of the run", e));
        }
        sqs.close();
        s3.close();
        if (failure != null) {
            throw failure;
        }
    }
}
