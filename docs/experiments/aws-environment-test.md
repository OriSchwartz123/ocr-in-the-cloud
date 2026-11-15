# Experiment: AWS Academy environment test

- Status: complete
- Date: 2026-11-13
- Code: none (manual checks in the AWS console and on the instances)
- Closed: "Can a machine image be created?" and "Does user-data run only on the first launch of an instance?" (Verify in the lab or in the documentation)

## Goal

Check in the AWS Academy lab the assumptions that the deployment depends on (0008, 0009), before writing the deployment code: instance permissions, creating a machine image, the behaviour of user-data, and the instance settings that the console offers.

## What was checked and what was found

### `LabInstanceProfile`

- Checked: an instance launched with `LabInstanceProfile` ran `aws sts get-caller-identity`, and downloaded files from S3.
- Found: the instance was identified as `assumed-role/LabRole`, and downloaded files from S3 without any key on the instance.
- Meaning: the permissions in the cloud work as planned in 0009, with no credentials on the instance.

### Machine image

- Checked: creating a machine image from an instance, and launching a new instance from it.
- Found: creating a machine image is allowed. The machine image `ocr-base-v1` (`ami-010444016b6bf3b31`) was created from an instance with Java 17 and Tesseract 5.5.0 installed. A new instance launched from it came up with both installed.
- Meaning: 0009 uses our own machine image. Tesseract from the repository is not needed with bytedeco (0010), so it is in `ocr-base-v1` only because of the OCR experiment.

### The start of the user-data script

- Checked: user-data with spaces before `#!/bin/bash`, and user-data with `#!/bin/bash` at the very start of the file.
- Found: with spaces before `#!/bin/bash`, the script did not run. `cloud-init status` returned `error`, with no other visible error. With `#!/bin/bash` at the start of the file: `status: done`.
- Meaning: the user-data that the code builds must start exactly with `#!/bin/bash` (0009). The failure is silent, so it is easy to miss.

### user-data on a restart

- Checked: the user-data script writes a line to a log file. The instance was rebooted, and `uptime -s` confirmed that it had started again.
- Found: after the reboot, no line was added to the log file. user-data runs only on the first launch of an instance.
- Meaning: an instance that the environment restarts in the next session comes up without its software running. This supports terminating instead of stopping, and the cleanup script (0008).

### CPU credit mode

- Found: `Credit specification: standard` can be set when launching a `t3` instance.
- Meaning: the choice of credit mode is possible. The decision is still open, together with the worker's instance type (`docs/open-questions.md`).

### Instance metadata

- Found: instances come with `IMDSv2: Required`. The option "Allow tags in instance metadata" is off by default. When it is on, an instance can read its own tags without a call to EC2.
- Meaning: an option for the manager to read its own "marked for shutdown" tag without a call to EC2. Not decided (`docs/open-questions.md`).

### EC2 Instance Connect

- Found: EC2 Instance Connect from the browser needs SSH to be open from AWS's addresses, not from the user's address. So in the experiment, SSH was opened from `0.0.0.0/0`.
- Meaning: this was for manual checks only. When the project launches instances, there is no need for such access.

### S3 bucket namespace

- Found: the screen for creating a bucket in S3 has a new option, `Account Regional namespace`. In the experiment, `Global namespace` was chosen.
- Not checked: how the new option affects bucket names and access from the code (`docs/open-questions.md`).

### Price

- The price of `t3.small` shown in the console: $0.0208 per hour.

## The OCR experiment in the same environment

The Linux run of the OCR comparison was made in this environment: `t3.small`, Ubuntu 26.04.1 LTS, `standard` credit mode. Results: `docs/experiments/ocr-comparison.md`.

## Checks of the first run of `sqs-s3-plumbing`

Date: 2026-11-14. Region `us-east-1`, SDK 2.57.0, credentials from the standard credentials file. Run with `mvnw.cmd -Paws-tests verify`. All tests passed, and `mvnw.cmd -Paws-leftovers verify` found no queue, bucket or object with the prefix `dsp-ocr-test-`.

### The retry strategy that is actually used (task 8.1)

- Found: the SQS client and the S3 client both log `DefaultStandardRetryStrategy`, `maxAttempts=3`. A local test also counts exactly 3 connections of each client to a server on this computer that closes every connection.
- Meaning: `RetryMode.STANDARD` gives three attempts in total, as 0020 assumes.

### Creating a bucket in the region of the settings (task 8.2)

- Found: a bucket created without a location constraint in `us-east-1` is in `us-east-1` (`getBucketLocation`), with no error; creating it again is not an error.
- Not checked: `us-west-2`. Only one region was checked. The code sends `locationConstraint` for it, which a local test covers, not AWS.

### A receive from a deleted queue (task 8.4)

- Found: `QueueDoesNotExistException`, error code `AWS.SimpleQueueService.NonExistentQueue`, HTTP status 400, 156 ms after the delete.
- Meaning: `AwsErrors.isQueueMissing` is right as it is.

### A delete after the visibility timeout (task 8.5)

- Found: a delete with the receipt handle of the last receive, 35 seconds after the receive (the default timeout is 30), succeeds, and the message does not come back.
- Meaning: the client may take longer than 30 seconds to build the HTML before it deletes its done message (0007). The order of the client's shutdown does not need to change.

### The error code of expired credentials (task 8.3)

- Not done here; moved to `client-aws-wiring` (`docs/roadmap.md`, item 5). The profile `expired-check` was used with `ExpiredCredentialsAwsTest`, and both calls (SQS `ListQueues`, S3 `ListBuckets`) succeeded, so its credentials were still valid. The test needs credentials that have really expired.

#### Done on 2026-11-14, with credentials that had really expired

Region `us-east-1`, SDK 2.57.0, `AWS_PROFILE=expired-check`, run with `mvnw.cmd -Paws-tests verify`.

- `ExpiredCredentialsAwsTest` (read-only):
  - SQS `ListQueues`: `SqsException`, code `ExpiredToken`, HTTP 403, `isExpiredCredentials=true`.
  - S3 `ListBuckets`: `S3Exception`, code `ExpiredToken`, HTTP 400, `isExpiredCredentials=true`.
- `ClientExpiredCredentialsAwsTest` (the whole client, with `terminate` given), status 1, and the client printed:
  ```
  Error: the AWS credentials have expired (creating the bucket).
  Start a new session (AWS Details), update the credentials file and run the client again.
  terminate was not sent.
  Nothing was left in AWS.
  ```
- Meaning: the code is the expected `ExpiredToken`, so `AwsErrors.EXPIRED_CREDENTIALS_CODES` and 0020 keep their content. The two services differ in the HTTP status (403 and 400), so the code, and not the status, is what the client recognizes. A test with both statuses is in `AwsErrorsTest`.

## The code of an invalid receipt handle (task 9.1 of `worker-loop`)

Date: 2026-11-14. Region `us-east-1`, SDK 2.57.0, credentials from the standard credentials file. Run with `mvnw.cmd -Paws-tests verify` (`WorkerLoopAwsTest`, `theCodesOfAnExtensionWithAHandleThatIsNoLongerValidAreRecognized`).

- A `ChangeMessageVisibility` with the receipt handle of a message that was deleted: `InvalidParameterValue`, `SqsException`, HTTP 400. This code is on no documented list (the SQS reference lists `ReceiptHandleIsInvalid` and `MessageNotInflight`). Decided by the student: a receipt handle error in an extension, a release and a delete only (0021, "The code of an invalid receipt handle on AWS").
- A `ChangeMessageVisibility` with the receipt handle of an earlier receive, after the message was released and received again: no error; the call succeeds.
- Meaning: the worker cannot tell by the error that an extension reached an earlier receive. 0021 explains why this does not hurt correctness (the limit of 5 minutes, and a duplicate result is harmless).

## The send time of a message, and a terminate sent before the manager starts (tasks 6.2 and 6.3 of `manager-core`)

Date: 2026-11-14. Region `us-east-1`, SDK 2.57.0, credentials from the standard credentials file. Run with `mvnw.cmd -Paws-tests` (`QueuesAwsTest`, `ManagerAwsTest`), with the prefix of each run.

- `SentTimestamp` of a received message is the time SQS accepted it, to the millisecond, and it is the same on every receive. In `QueuesAwsTest`, a message that the computer sent between 12:52:33.868Z and 12:52:34.065Z had the send time 12:52:34.046Z; the second message, sent 1.1 seconds later, had 12:52:35.303Z. The computer's clock and SQS's agreed to within the length of the call on this computer.
- A `terminate` sent 3 seconds before the manager started: the manager's log said `sent at 2026-11-14T12:53:07.752Z, before the launch at 2026-11-14T12:53:10.782Z` (a difference of 3.03 seconds), deleted the message, ignored it, and went on to serve a task (0008, 0022).
- Meaning: on this computer the rule of the send time against the start of the process works with a difference of 3 seconds. The two clocks are different ones (SQS's and the computer's); on EC2 `ec2-deployment` takes the launch time of the instance (0022, "The launch time").

### `LabInstanceProfile` through the product: a missing input file (P4 of `ec2-deployment`, task 7.3)

- Done on 2026-11-15, on EC2, with the manager running under `LabInstanceProfile`: a task whose input file key does not exist was sent to the shared input queue.
- Found: the manager ended it with a done message with `input file not found: <bucket>/tasks/<task ID>/input.txt`, and went on to serve the other task. It did not exit on `AccessDenied`.
- Meaning: with the instance profile, S3 answers a missing key as it does with the credentials file, so the reading of a missing input file (0022) and 0020 need no change. The run is in `docs/experiments/ec2-full-run.md`.
