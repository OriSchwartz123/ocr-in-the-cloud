package dsp.ocr.common;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Bucket;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.BucketLocationConstraint;
import software.amazon.awssdk.services.s3.model.CreateBucketConfiguration;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.Delete;
import software.amazon.awssdk.services.s3.model.DeleteBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.waiters.S3Waiter;

/**
 * The S3 operations that every component uses (design D6). No state except the SDK client; it has no failure policy:
 * an SDK exception reaches the caller. It returns bytes and streams only: decoding a text is the client's work.
 */
public final class Storage {
    private final S3Client s3;

    public Storage(S3Client s3) {
        this.s3 = s3;
    }

    /**
     * Creates the bucket in the given region unless the account already owns it (decision 0006). In us-east-1 the
     * request must have no location constraint; in every other region it must have one.
     */
    public void createBucketIfMissing(String bucket, String region) {
        CreateBucketRequest.Builder request = CreateBucketRequest.builder().bucket(bucket);
        if (!"us-east-1".equals(region)) {
            request.createBucketConfiguration(CreateBucketConfiguration.builder()
                    .locationConstraint(BucketLocationConstraint.fromValue(region)).build());
        }
        try {
            s3.createBucket(request.build());
        } catch (BucketAlreadyOwnedByYouException e) {
            return;
        } catch (BucketAlreadyExistsException e) {
            throw new IllegalStateException("bucket '" + bucket + "' (setting s3.bucket) already exists and belongs to "
                    + "another AWS account; choose another name", e);
        }
        try (S3Waiter waiter = S3Waiter.builder().client(s3).build()) {
            waiter.waitUntilBucketExists(HeadBucketRequest.builder().bucket(bucket).build());
        }
    }

    public void upload(S3Location location, Path file) {
        s3.putObject(PutObjectRequest.builder().bucket(location.bucket()).key(location.key()).build(),
                RequestBody.fromFile(file));
    }

    /**
     * Uploads a text as its UTF-8 bytes, with the content type {@code text/plain; charset=utf-8} (0006, "The key of a
     * text object"). A second upload to the same key replaces the first. No file is written to the disk.
     */
    public void uploadText(S3Location location, String text) {
        s3.putObject(PutObjectRequest.builder().bucket(location.bucket()).key(location.key())
                        .contentType("text/plain; charset=utf-8").build(),
                RequestBody.fromBytes(text.getBytes(StandardCharsets.UTF_8)));
    }

    /** The size and the ETag of an object. For an object uploaded in one part the ETag is the MD5 of its content. */
    public record ObjectInfo(long size, String etag) {
    }

    /** The size and the ETag of the object, without its content, or empty if the key does not exist (0009, "Uploading the JARs"). */
    public Optional<ObjectInfo> head(S3Location location) {
        try {
            var response = s3.headObject(HeadObjectRequest.builder().bucket(location.bucket()).key(location.key()).build());
            return Optional.of(new ObjectInfo(response.contentLength(), response.eTag().replace("\"", "")));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    /** The object as a stream, or empty if the key does not exist. The caller closes the stream. */
    public Optional<InputStream> open(S3Location location) {
        try {
            return Optional.of(s3.getObject(GetObjectRequest.builder()
                    .bucket(location.bucket()).key(location.key()).build()));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    /** The object as bytes, or empty if the key does not exist. */
    public Optional<byte[]> readBytes(S3Location location) {
        try {
            return Optional.of(s3.getObjectAsBytes(GetObjectRequest.builder()
                    .bucket(location.bucket()).key(location.key()).build()).asByteArray());
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    /**
     * Deletes every object whose key starts with the prefix, one delete call for each page of up to 1,000 keys.
     * The prefix must end with "/", so that "tasks/ID/" never matches "tasks/IDx/...".
     */
    public void deleteFolder(String bucket, String prefix) {
        if (!prefix.endsWith("/")) {
            throw new IllegalArgumentException("folder prefix must end with '/' but was '" + prefix + "'");
        }
        var pages = s3.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(bucket).prefix(prefix).build());
        for (var page : pages) {
            List<ObjectIdentifier> keys = new ArrayList<>();
            for (S3Object object : page.contents()) {
                keys.add(ObjectIdentifier.builder().key(object.key()).build());
            }
            if (keys.isEmpty()) {
                continue;
            }
            DeleteObjectsResponse response = s3.deleteObjects(DeleteObjectsRequest.builder()
                    .bucket(bucket).delete(Delete.builder().objects(keys).build()).build());
            if (response.hasErrors() && !response.errors().isEmpty()) {
                var first = response.errors().get(0);
                throw new IllegalStateException("S3 could not delete " + response.errors().size() + " object(s) of '"
                        + prefix + "' in bucket '" + bucket + "'; first: key=" + first.key() + " code=" + first.code()
                        + " message=" + first.message());
            }
        }
    }

    /**
     * Every key that starts with the prefix ({@code ""} for the whole bucket), through the paginator, in the order S3
     * lists them. The cleanup script uses it to show and to delete what is in the bucket (0008).
     */
    public List<String> keys(String bucket, String prefix) {
        List<String> keys = new ArrayList<>();
        s3.listObjectsV2Paginator(ListObjectsV2Request.builder().bucket(bucket).prefix(prefix).build())
                .forEach(page -> page.contents().forEach(object -> keys.add(object.key())));
        return keys;
    }

    /** Whether the account has the bucket; it never creates it. A bucket that belongs to another account is an error. */
    public boolean bucketExists(String bucket) {
        try {
            s3.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
            return true;
        } catch (NoSuchBucketException e) {
            return false;
        }
    }

    /** The names of the account's buckets that start with the prefix (filtered here, whatever the SDK's own filter). */
    public List<String> bucketsWithPrefix(String prefix) {
        return s3.listBuckets().buckets().stream().map(Bucket::name).filter(name -> name.startsWith(prefix)).toList();
    }

    /** Deletes an empty bucket. A bucket with objects is an error from S3; the caller deletes the objects first. */
    public void deleteBucket(String bucket) {
        s3.deleteBucket(DeleteBucketRequest.builder().bucket(bucket).build());
    }

    /**
     * Deletes every object of the bucket whatever its key: the folders found at the top level, one by one with
     * {@link #deleteFolder}, and a key at the root of the bucket by itself. The bucket stays. Returns the number of
     * objects it found. Used by the cleanup script (0008).
     */
    public int deleteAllObjects(String bucket) {
        List<String> keys = keys(bucket, "");
        java.util.Set<String> folders = new java.util.TreeSet<>();
        List<String> rootKeys = new ArrayList<>();
        for (String key : keys) {
            int slash = key.indexOf('/');
            if (slash < 0) {
                rootKeys.add(key);
            } else {
                folders.add(key.substring(0, slash + 1));
            }
        }
        for (String folder : folders) {
            deleteFolder(bucket, folder);
        }
        for (String key : rootKeys) {
            s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build());
        }
        return keys.size();
    }
}
