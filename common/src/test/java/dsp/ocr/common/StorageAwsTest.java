package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.core.sync.RequestBody;

/** Against the real S3 (design D10), only with {@code mvnw -Paws-tests verify}. The bucket is the run's own. */
@Tag("aws")
class StorageAwsTest {
    private AwsTestRun run;
    private Storage storage;
    private String bucket;

    @BeforeEach
    void setUp() {
        run = AwsTestRun.create();
        storage = run.storage();
        bucket = run.createBucket();
    }

    @AfterEach
    void tearDown() {
        run.close();
    }

    @Test
    void bucketIsInTheRegionOfTheSettingsAndCreatingItAgainIsNotAnError() {
        storage.createBucketIfMissing(bucket, run.region());
        String constraint = run.s3().getBucketLocation(r -> r.bucket(bucket)).locationConstraintAsString();
        // S3 answers an empty location for us-east-1.
        String actual = constraint == null || constraint.isEmpty() ? "us-east-1" : constraint;
        System.out.println("StorageAwsTest: bucket " + bucket + " is in " + actual + ", settings say " + run.region());
        assertEquals(run.region(), actual);
    }

    /**
     * 0020, Consequences: S3 answers AccessDenied instead of NoSuchKey for a missing key when the caller may not list
     * the bucket. With the permissions of the lab, a missing key must give an empty result, not an exception.
     */
    @Test
    void aKeyThatDoesNotExistGivesEmptyAndNotAccessDenied() throws Exception {
        S3Location missing = new S3Location(bucket, "tasks/x/no-such-key");
        assertEquals(Optional.empty(), storage.readBytes(missing));
        assertEquals(Optional.empty(), storage.open(missing));
    }

    @Test
    void uploadThenReadBytesAndOpenGiveTheSameBytes(@TempDir Path dir) throws Exception {
        byte[] content = "hello\nworld".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(dir.resolve("f.txt"), content);
        S3Location location = new S3Location(bucket, "tasks/x/f.txt");
        storage.upload(location, file);
        assertArrayEquals(content, storage.readBytes(location).orElseThrow());
        try (InputStream in = storage.open(location).orElseThrow()) {
            assertArrayEquals(content, in.readAllBytes());
        }
    }

    @Test
    void aMissingKeyGivesAnEmptyResult() {
        S3Location missing = new S3Location(bucket, "tasks/none");
        assertEquals(Optional.empty(), storage.readBytes(missing));
        assertEquals(Optional.empty(), storage.open(missing));
    }

    @Test
    void deleteFolderOf1005ObjectsLeavesNoneAndKeepsAnObjectOutsideThePrefix() {
        IntStream.range(0, 1005).parallel().forEach(i -> run.s3().putObject(
                r -> r.bucket(bucket).key("tasks/ID/line-" + i), RequestBody.fromString("x")));
        run.s3().putObject(r -> r.bucket(bucket).key("tasks/IDx/line-0"), RequestBody.fromString("x"));
        storage.deleteFolder(bucket, "tasks/ID/");
        List<String> left = run.s3().listObjectsV2Paginator(r -> r.bucket(bucket)).contents().stream()
                .map(o -> o.key()).toList();
        assertEquals(List.of("tasks/IDx/line-0"), left);
        assertTrue(true);
    }

    /** cleanup-script, 1.3: keys, bucketExists, bucketsWithPrefix and deleteAllObjects on the run's own bucket. */
    @Test
    void keysBucketsAndDeleteAllObjectsWorkOnTheRunsBucket() {
        for (String key : List.of("tasks/t1/input.txt", "tasks/t1/texts/1.txt", "jars/manager.jar", "logs/worker-i-1.log", "stray.txt")) {
            storage.uploadText(new S3Location(bucket, key), "x");
        }
        assertEquals(5, storage.keys(bucket, "").size());
        assertEquals(2, storage.keys(bucket, "tasks/").size());
        assertTrue(storage.bucketExists(bucket));
        assertTrue(storage.bucketsWithPrefix(AwsTestRun.PREFIX + run.runId()).contains(bucket));
        assertEquals(5, storage.deleteAllObjects(bucket));
        assertTrue(storage.keys(bucket, "").isEmpty());
        assertTrue(storage.bucketExists(bucket), "the bucket stays");
    }

    @Test
    void aBucketThatDoesNotExistIsNotCreatedByBucketExists() {
        assertEquals(false, storage.bucketExists(AwsTestRun.PREFIX + run.runId() + "-none"));
        assertEquals(false, storage.bucketsWithPrefix(AwsTestRun.PREFIX + run.runId() + "-none").contains(AwsTestRun.PREFIX + run.runId() + "-none"));
    }
}
