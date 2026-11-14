package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Object;

/** The fake is test code that other tests trust, so it has tests of its own (task 6.1). */
class FakeS3Test {
    private final FakeS3 s3 = new FakeS3();

    private void createBucket(String name) {
        s3.createBucket(CreateBucketRequest.builder().bucket(name).build());
    }

    private void put(String bucket, String key, String text) {
        s3.putObject(r -> r.bucket(bucket).key(key), RequestBody.fromString(text));
    }

    @Test
    void objectsAreKeptByBucketAndKey() {
        createBucket("a");
        createBucket("b");
        put("a", "k", "in a");
        put("b", "k", "in b");
        assertArrayEquals("in a".getBytes(), s3.getObjectAsBytes(r -> r.bucket("a").key("k")).asByteArray());
        assertArrayEquals("in b".getBytes(), s3.getObjectAsBytes(r -> r.bucket("b").key("k")).asByteArray());
    }

    @Test
    void listPaginatorGetsPagesOfTheGivenSize() {
        createBucket("a");
        for (int i = 0; i < 5; i++) {
            put("a", "p/" + i, "x");
        }
        put("a", "other", "x");
        s3.setPageSize(2);
        List<Integer> pageSizes = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (var page : s3.listObjectsV2Paginator(r -> r.bucket("a").prefix("p/"))) {
            pageSizes.add(page.contents().size());
            page.contents().stream().map(S3Object::key).forEach(keys::add);
        }
        assertEquals(List.of(2, 2, 1), pageSizes);
        assertEquals(List.of("p/0", "p/1", "p/2", "p/3", "p/4"), keys);
    }

    @Test
    void missingKeyThrowsNoSuchKey() {
        createBucket("a");
        assertThrows(NoSuchKeyException.class, () -> s3.getObjectAsBytes(r -> r.bucket("a").key("none")));
    }

    @Test
    void createBucketThrowsWhereS3Throws() {
        createBucket("a");
        assertThrows(BucketAlreadyOwnedByYouException.class, () -> createBucket("a"));
        s3.addForeignBucket("taken");
        assertThrows(BucketAlreadyExistsException.class, () -> createBucket("taken"));
    }

    @Test
    void anExceptionSetForTheNextCallIsThrownOnce() {
        createBucket("a");
        RuntimeException error = new IllegalStateException("boom");
        s3.failNext("putObject", error);
        assertSame(error, assertThrows(IllegalStateException.class, () -> put("a", "k", "x")));
        put("a", "k", "x");
        assertEquals(List.of("k"), s3.keys("a"));
    }
}
