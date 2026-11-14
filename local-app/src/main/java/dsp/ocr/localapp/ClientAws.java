package dsp.ocr.localapp;

import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Storage;

/**
 * What one run of the client talks to (design D1): the shared SQS and S3 code, the queue names, the bucket and its
 * region. The product builds it from the settings, the AWS tests from an {@code AwsTestRun}. It does not own or close
 * the SDK clients.
 */
record ClientAws(Queues queues, Storage storage, QueueNames names, String bucket, String region) {
}
