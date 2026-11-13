package dsp.ocr.common;

/** Where an object is in S3: a non-empty bucket and a non-empty key. */
public record S3Location(String bucket, String key) {
    public S3Location {
        Checks.requireText("bucket", bucket);
        Checks.requireText("key", key);
    }
}
