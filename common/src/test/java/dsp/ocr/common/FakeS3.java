package dsp.ocr.common;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.http.SdkHttpResponse;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.Bucket;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.CreateBucketResponse;
import software.amazon.awssdk.services.s3.model.DeleteBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteBucketResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.DeletedObject;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListBucketsRequest;
import software.amazon.awssdk.services.s3.model.ListBucketsResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * An in-memory S3 for local tests (design D9). It implements only the methods that the code calls; every other method
 * keeps the SDK's default, which throws. Listing returns pages of {@link #setPageSize} keys, so the page boundary of a
 * delete is tested with a few objects.
 */
public final class FakeS3 implements S3Client {
    private final Map<String, TreeMap<String, byte[]>> buckets = new HashMap<>();
    private final Set<String> foreignBuckets = new HashSet<>();
    private final Set<String> undeletableKeys = new HashSet<>();
    private final Map<String, RuntimeException> failures = new HashMap<>();
    private final Map<String, Integer> skips = new HashMap<>();
    private int pageSize = 1000;
    public final List<CreateBucketRequest> createRequests = new ArrayList<>();
    public final List<DeleteObjectsRequest> deleteObjectsRequests = new ArrayList<>();
    public final List<PutObjectRequest> putRequests = new ArrayList<>();

    public synchronized void setPageSize(int pageSize) {
        this.pageSize = pageSize;
    }

    /** A bucket of another account: creating it throws BucketAlreadyExistsException. */
    public synchronized void addForeignBucket(String bucket) {
        foreignBuckets.add(bucket);
    }

    /** Deleting this key is reported as an error in the response of deleteObjects, as S3 may do for one key. */
    public synchronized void makeUndeletable(String key) {
        undeletableKeys.add(key);
    }

    /** The given exception is thrown by the next call of the named method (for example "getObject"), once. */
    public synchronized void failNext(String method, RuntimeException error) {
        failures.put(method, error);
    }

    public synchronized boolean bucketExists(String bucket) {
        return buckets.containsKey(bucket);
    }

    public synchronized List<String> bucketNames() {
        return List.copyOf(buckets.keySet());
    }

    public synchronized List<String> keys(String bucket) {
        return List.copyOf(buckets.get(bucket).keySet());
    }

    /** The bytes of an object, or null if there is none. */
    public synchronized byte[] bytes(String bucket, String key) {
        TreeMap<String, byte[]> objects = buckets.get(bucket);
        return objects == null ? null : objects.get(key);
    }

    public synchronized void put(String bucket, String key, byte[] bytes) {
        buckets.computeIfAbsent(bucket, b -> new TreeMap<>()).put(key, bytes);
    }

    /** The exception is thrown by the call of the named method after {@code calls} calls that succeed, once. */
    public synchronized void failAfter(String method, int calls, RuntimeException error) {
        failures.put(method, error);
        skips.put(method, calls);
    }

    private void maybeFail(String method) {
        Integer skip = skips.get(method);
        if (skip != null && skip > 0) {
            skips.put(method, skip - 1);
            return;
        }
        RuntimeException error = failures.remove(method);
        if (error != null) {
            throw error;
        }
    }

    private TreeMap<String, byte[]> bucket(String name) {
        TreeMap<String, byte[]> bucket = buckets.get(name);
        if (bucket == null) {
            throw NoSuchBucketException.builder().message("The specified bucket does not exist").build();
        }
        return bucket;
    }

    @Override
    public synchronized CreateBucketResponse createBucket(CreateBucketRequest request) {
        maybeFail("createBucket");
        createRequests.add(request);
        if (foreignBuckets.contains(request.bucket())) {
            throw BucketAlreadyExistsException.builder().message("The requested bucket name is not available.").build();
        }
        if (buckets.containsKey(request.bucket())) {
            throw BucketAlreadyOwnedByYouException.builder()
                    .message("Your previous request to create the named bucket succeeded and you already own it.").build();
        }
        buckets.put(request.bucket(), new TreeMap<>());
        return CreateBucketResponse.builder().build();
    }

    @Override
    public synchronized HeadBucketResponse headBucket(HeadBucketRequest request) {
        maybeFail("headBucket");
        bucket(request.bucket());
        // The waiter decides "the bucket exists" from the HTTP status of the response, so the fake gives it one.
        return (HeadBucketResponse) HeadBucketResponse.builder()
                .sdkHttpResponse(SdkHttpResponse.builder().statusCode(200).build()).build();
    }

    @Override
    public synchronized DeleteBucketResponse deleteBucket(DeleteBucketRequest request) {
        maybeFail("deleteBucket");
        if (!bucket(request.bucket()).isEmpty()) {
            throw S3Exception.builder().message("The bucket you tried to delete is not empty").statusCode(409).build();
        }
        buckets.remove(request.bucket());
        return DeleteBucketResponse.builder().build();
    }

    @Override
    public synchronized ListBucketsResponse listBuckets(ListBucketsRequest request) {
        maybeFail("listBuckets");
        List<Bucket> list = buckets.keySet().stream().map(n -> Bucket.builder().name(n).build()).toList();
        return ListBucketsResponse.builder().buckets(list).build();
    }

    @Override
    public synchronized PutObjectResponse putObject(PutObjectRequest request, RequestBody body) {
        maybeFail("putObject");
        putRequests.add(request);
        try (var in = body.contentStreamProvider().newStream()) {
            bucket(request.bucket()).put(request.key(), in.readAllBytes());
        } catch (IOException e) {
            throw SdkClientException.create("cannot read the body", e);
        }
        return PutObjectResponse.builder().build();
    }

    @Override
    public synchronized <T> T getObject(GetObjectRequest request, ResponseTransformer<GetObjectResponse, T> transformer) {
        maybeFail("getObject");
        byte[] bytes = bucket(request.bucket()).get(request.key());
        if (bytes == null) {
            throw NoSuchKeyException.builder().message("The specified key does not exist.").build();
        }
        try {
            return transformer.transform(GetObjectResponse.builder().contentLength((long) bytes.length).build(),
                    AbortableInputStream.create(new ByteArrayInputStream(bytes)));
        } catch (Exception e) {
            throw SdkClientException.create("transformer failed", e);
        }
    }

    /** The size, and as the ETag the MD5 of the content in quotes, as S3 gives for an object uploaded in one part. */
    @Override
    public synchronized HeadObjectResponse headObject(HeadObjectRequest request) {
        maybeFail("headObject");
        byte[] bytes = bucket(request.bucket()).get(request.key());
        if (bytes == null) {
            throw NoSuchKeyException.builder().message("Not Found").build();
        }
        try {
            byte[] md5 = java.security.MessageDigest.getInstance("MD5").digest(bytes);
            return HeadObjectResponse.builder().contentLength((long) bytes.length)
                    .eTag("\"" + java.util.HexFormat.of().formatHex(md5) + "\"").build();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public synchronized ListObjectsV2Response listObjectsV2(ListObjectsV2Request request) {
        maybeFail("listObjectsV2");
        String prefix = request.prefix() == null ? "" : request.prefix();
        String after = request.continuationToken();   // the token is the last key of the previous page
        List<String> matching = bucket(request.bucket()).keySet().stream()
                .filter(k -> k.startsWith(prefix) && (after == null || k.compareTo(after) > 0)).toList();
        List<String> page = matching.subList(0, Math.min(pageSize, matching.size()));
        boolean truncated = matching.size() > page.size();
        ListObjectsV2Response.Builder response = ListObjectsV2Response.builder()
                .contents(page.stream().map(k -> S3Object.builder().key(k).build()).toList())
                .keyCount(page.size()).isTruncated(truncated);
        if (truncated) {
            response.nextContinuationToken(page.get(page.size() - 1));
        }
        return response.build();
    }

    @Override
    public synchronized DeleteObjectResponse deleteObject(DeleteObjectRequest request) {
        maybeFail("deleteObject");
        bucket(request.bucket()).remove(request.key());
        return DeleteObjectResponse.builder().build();
    }

    @Override
    public synchronized DeleteObjectsResponse deleteObjects(DeleteObjectsRequest request) {
        maybeFail("deleteObjects");
        deleteObjectsRequests.add(request);
        TreeMap<String, byte[]> bucket = bucket(request.bucket());
        List<DeletedObject> deleted = new ArrayList<>();
        List<S3Error> errors = new ArrayList<>();
        for (ObjectIdentifier id : request.delete().objects()) {
            if (undeletableKeys.contains(id.key())) {
                errors.add(S3Error.builder().key(id.key()).code("AccessDenied").message("Access Denied").build());
            } else {
                bucket.remove(id.key());
                deleted.add(DeletedObject.builder().key(id.key()).build());
            }
        }
        return DeleteObjectsResponse.builder().deleted(deleted).errors(errors).build();
    }

    @Override
    public String serviceName() {
        return "s3";
    }

    @Override
    public void close() {
    }
}
