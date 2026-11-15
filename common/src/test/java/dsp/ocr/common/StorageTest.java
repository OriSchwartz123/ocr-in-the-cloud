package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.s3.model.BucketLocationConstraint;

/** Task 6.2, on FakeS3. */
class StorageTest {
    private final FakeS3 s3 = new FakeS3();
    private final Storage storage = new Storage(s3);

    @Test
    void usEast1HasNoLocationConstraint() {
        storage.createBucketIfMissing("b", "us-east-1");
        assertNull(s3.createRequests.get(0).createBucketConfiguration());
        assertTrue(s3.bucketExists("b"));
    }

    @Test
    void otherRegionsHaveTheLocationConstraint() {
        storage.createBucketIfMissing("b", "us-west-2");
        assertEquals(BucketLocationConstraint.US_WEST_2,
                s3.createRequests.get(0).createBucketConfiguration().locationConstraint());
    }

    @Test
    void bucketThatTheAccountAlreadyOwnsIsNotAnError() {
        storage.createBucketIfMissing("b", "us-east-1");
        storage.createBucketIfMissing("b", "us-east-1");
        assertEquals(2, s3.createRequests.size());
    }

    @Test
    void bucketOfAnotherAccountThrowsAnExceptionThatNamesTheBucketAndTheSetting() {
        s3.addForeignBucket("taken");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> storage.createBucketIfMissing("taken", "us-east-1"));
        assertTrue(error.getMessage().contains("taken"), error.getMessage());
        assertTrue(error.getMessage().contains("s3.bucket"), error.getMessage());
    }

    @Test
    void uploadThenReadBytesAndOpenGiveTheSameBytes(@TempDir Path dir) throws IOException {
        storage.createBucketIfMissing("b", "us-east-1");
        byte[] content = "hello\nworld".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(dir.resolve("f.txt"), content);
        S3Location location = new S3Location("b", "tasks/x/f.txt");
        storage.upload(location, file);
        assertArrayEquals(content, storage.readBytes(location).orElseThrow());
        try (InputStream in = storage.open(location).orElseThrow()) {
            assertArrayEquals(content, in.readAllBytes());
        }
    }

    @Test
    void missingKeyGivesEmptyResults() {
        storage.createBucketIfMissing("b", "us-east-1");
        S3Location missing = new S3Location("b", "none");
        assertEquals(Optional.empty(), storage.readBytes(missing));
        assertEquals(Optional.empty(), storage.open(missing));
    }

    @Test
    void deleteFolderDeletesFiveObjectsInThreeCallsAndKeepsTheOthers() {
        storage.createBucketIfMissing("b", "us-east-1");
        s3.setPageSize(2);
        for (int i = 0; i < 5; i++) {
            s3.put("b", "tasks/ID/line-" + i, new byte[] {1});
        }
        s3.put("b", "tasks/IDx/line-0", new byte[] {1});
        storage.deleteFolder("b", "tasks/ID/");
        assertEquals(3, s3.deleteObjectsRequests.size());
        assertEquals(java.util.List.of("tasks/IDx/line-0"), s3.keys("b"));
    }

    @Test
    void deleteFolderRejectsAPrefixWithoutASlashAtTheEnd() {
        storage.createBucketIfMissing("b", "us-east-1");
        assertThrows(IllegalArgumentException.class, () -> storage.deleteFolder("b", "tasks/ID"));
    }

    @Test
    void errorReportedForOneKeyInTheDeleteResponseFailsTheCall() {
        storage.createBucketIfMissing("b", "us-east-1");
        s3.put("b", "tasks/ID/a", new byte[] {1});
        s3.put("b", "tasks/ID/b", new byte[] {1});
        s3.makeUndeletable("tasks/ID/b");
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> storage.deleteFolder("b", "tasks/ID/"));
        assertTrue(error.getMessage().contains("tasks/ID/b"), error.getMessage());
    }

    // ---- uploadText (worker-loop, 3.1)

    @Test
    void uploadTextStoresExactlyTheUtf8BytesWithTheContentType() {
        storage.createBucketIfMissing("b", "us-east-1");
        String text = "שלום €";
        storage.uploadText(new S3Location("b", "tasks/x/texts/7.txt"), text);
        assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), s3.bytes("b", "tasks/x/texts/7.txt"));
        assertEquals("text/plain; charset=utf-8", s3.putRequests.get(0).contentType());
    }

    @Test
    void uploadTextOfAnEmptyTextGivesAnEmptyObject() {
        storage.createBucketIfMissing("b", "us-east-1");
        storage.uploadText(new S3Location("b", "k"), "");
        assertArrayEquals(new byte[0], s3.bytes("b", "k"));
    }

    @Test
    void aSecondUploadTextToTheSameKeyReplacesTheFirst() {
        storage.createBucketIfMissing("b", "us-east-1");
        storage.uploadText(new S3Location("b", "k"), "first");
        storage.uploadText(new S3Location("b", "k"), "second");
        assertArrayEquals("second".getBytes(StandardCharsets.UTF_8), s3.bytes("b", "k"));
        assertEquals(1, s3.keys("b").size());
    }

    // ---- head: the size and the ETag of an object, for the upload of the JARs (ec2-deployment, 0009)

    @Test
    void headOfAnObjectGivesItsSizeAndTheMd5AsEtagWithoutQuotes() {
        storage.createBucketIfMissing("b", "us-east-1");
        s3.put("b", "jars/worker.jar", "hello".getBytes(StandardCharsets.UTF_8));
        Storage.ObjectInfo info = storage.head(new S3Location("b", "jars/worker.jar")).orElseThrow();
        assertEquals(5, info.size());
        assertEquals("5d41402abc4b2a76b9719d911017c592", info.etag());   // the MD5 of "hello"
    }

    @Test
    void headOfAKeyThatDoesNotExistIsEmpty() {
        storage.createBucketIfMissing("b", "us-east-1");
        assertTrue(storage.head(new S3Location("b", "jars/worker.jar")).isEmpty());
    }

    @Test
    void headOfAnotherFailureReachesTheCaller() {
        storage.createBucketIfMissing("b", "us-east-1");
        s3.failNext("headObject", software.amazon.awssdk.core.exception.SdkClientException.create("no route"));
        assertThrows(software.amazon.awssdk.core.exception.SdkClientException.class,
                () -> storage.head(new S3Location("b", "k")));
    }

    // ---- the cleanup script (0008)

    @Test
    void keysGivesEveryKeyUnderThePrefixAcrossPagesAndEveryKeyForTheEmptyPrefix() {
        s3.setPageSize(2);
        storage.createBucketIfMissing("b", "us-east-1");
        for (String key : List.of("tasks/1/a", "tasks/1/b", "tasks/2/c", "jars/x", "logs/y")) {
            s3.put("b", key, new byte[0]);
        }
        assertEquals(List.of("tasks/1/a", "tasks/1/b", "tasks/2/c"), storage.keys("b", "tasks/"));
        assertEquals(5, storage.keys("b", "").size());
    }

    @Test
    void bucketExistsIsFalseForABucketThatDoesNotExistAndCreatesNothing() {
        assertFalse(storage.bucketExists("b"));
        assertTrue(s3.createRequests.isEmpty());
        storage.createBucketIfMissing("b", "us-east-1");
        assertTrue(storage.bucketExists("b"));
    }

    @Test
    void bucketsWithPrefixGivesOnlyTheBucketsWithThePrefix() {
        storage.createBucketIfMissing("dsp-ocr-test-1", "us-east-1");
        storage.createBucketIfMissing("dsp-ocr-test-2", "us-east-1");
        storage.createBucketIfMissing("photos", "us-east-1");
        assertEquals(List.of("dsp-ocr-test-1", "dsp-ocr-test-2"), storage.bucketsWithPrefix("dsp-ocr-test-").stream().sorted().toList());
    }

    @Test
    void deleteBucketRemovesAnEmptyBucket() {
        storage.createBucketIfMissing("b", "us-east-1");
        storage.deleteBucket("b");
        assertFalse(s3.bucketExists("b"));
    }

    @Test
    void deleteAllObjectsDeletesEveryFolderAndARootKeyAndKeepsTheBucket() {
        s3.setPageSize(2);
        storage.createBucketIfMissing("b", "us-east-1");
        for (String key : List.of("tasks/1/input.txt", "tasks/1/texts/1.txt", "jars/manager.jar", "jars/worker.jar",
                "logs/worker-i-1.log", "stray.txt")) {
            s3.put("b", key, new byte[0]);
        }
        assertEquals(6, storage.deleteAllObjects("b"));
        assertTrue(s3.bucketExists("b"));
        assertTrue(s3.keys("b").isEmpty());
    }

    @Test
    void deleteAllObjectsOfAnEmptyBucketIsZero() {
        storage.createBucketIfMissing("b", "us-east-1");
        assertEquals(0, storage.deleteAllObjects("b"));
    }

    @Test
    void deleteAllObjectsFailsWhenAKeyCannotBeDeleted() {
        storage.createBucketIfMissing("b", "us-east-1");
        s3.put("b", "tasks/1/a", new byte[0]);
        s3.makeUndeletable("tasks/1/a");
        assertThrows(IllegalStateException.class, () -> storage.deleteAllObjects("b"));
    }
}
