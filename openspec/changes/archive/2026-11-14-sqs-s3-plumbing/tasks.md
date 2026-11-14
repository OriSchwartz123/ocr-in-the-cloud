# Tasks

Every task is first verified locally, with `mvnw.cmd clean verify`, which needs no AWS account, no credentials and no internet (assignment p. 5). A task marked **[AWS]** runs only afterwards, with `mvnw.cmd -Paws-tests verify`, with the student's approval, using the credentials of the standard credentials file and the region from `config/app.properties`. Never write a key in a command, a file or a log.

## 1. Remaining decisions

- [x] 1.1 Record the student's answers to Q2–Q10 in the decision files named in each question (0001, 0006, 0009, 0012, 0020), each under its own subheading in every section, with the reasons and the rejected options; update `docs/decisions/README.md`. Record Q1 and Q11–Q13 as P1–P4 in proposal.md. Verify: no Q section is left in proposal.md.
- [x] 1.2 Split the change (P1): move the client's run to the new roadmap item 5, `client-aws-wiring`, with the answers it implements, renumber the items after it, and take the `local-application` delta out of this change. Add the open question about running the manager and the worker locally (0009, Q3) to `docs/open-questions.md`. Verify: `openspec validate sqs-s3-plumbing --strict` passes.

## 2. Build and test setup

- [x] 2.1 Add `software.amazon.awssdk:sqs` and `software.amazon.awssdk:s3`, with no version, to `common/pom.xml`; the version comes from the BOM (0009). Verify: `mvnw.cmd -pl common dependency:tree` shows both at 2.57.0, and no `com.amazonaws` artifact. The existing tests pass.
- [x] 2.2 Check that the SDK methods of design D2, D4, D5 and D6 exist in 2.57.0, by compiling a short probe in the test code of `common` that only refers to them:
  - `ClientOverrideConfiguration.Builder.retryStrategy(RetryMode)`.
  - Reading back the strategy and its `maxAttempts()`.
  - `ProfileCredentialsProvider.create()` and `InstanceProfileCredentialsProvider.create()`.
  - `ReceiveMessageRequest.Builder.messageSystemAttributeNames(...)`.
  - `QueueDoesNotExistException`, `QueueNameExistsException`, `BucketAlreadyOwnedByYouException`, `BucketAlreadyExistsException`, `NoSuchKeyException`.
  - `S3Waiter.builder()`.

  Verify: it compiles. If anything is missing, stop and report it with the alternative (0009). Then delete the probe.
- [x] 2.3 In the root POM, make surefire exclude the tags `aws` and `aws-leftovers`. Add the profiles `aws-tests` and `aws-leftovers`, each of which runs only its own tag and passes `settings.file` (design D10, P3). Verify:
  - `mvnw.cmd clean verify`, with `AWS_SHARED_CREDENTIALS_FILE` pointing to a file that does not exist, passes, and its report shows no tagged test run.
  - `mvnw.cmd -Paws-tests verify`, with no tagged test yet, runs none and passes.

## 3. The AWS clients and recognizing errors

- [x] 3.1 Add `CredentialsSource` and `AwsClients`, with the region from the settings, one source of credentials per component, and `RetryMode.STANDARD` (design D2, 0009, 0020). Verify with local tests:
  - A client created from settings with `us-west-2` has that region.
  - The test of design D9, against a closed port on `127.0.0.1` with `AnonymousCredentialsProvider`, counts exactly 3 attempts, for the SQS client and the S3 client of both sources.
  - The configured strategy reads back as `standard` with 3 attempts.
  - No test reads a credentials file or makes a call to AWS.
- [x] 3.2 Check the source of the credentials (design D9). Verify with a local test, with no call: a client created with `CREDENTIALS_FILE` has a profile provider, one created with `INSTANCE_PROFILE` has an instance profile provider, and neither has a chain.
- [x] 3.3 Add `AwsErrors` (design D7). Verify with unit tests:
  - An `AwsServiceException` with the error code `ExpiredToken` is expired credentials, also when it is the cause of another exception.
  - The codes `AccessDenied` and `InvalidClientTokenId`, and an `SdkClientException` with no code, are not.
  - `QueueDoesNotExistException` is a missing queue, and another `SqsException` is not.
  - The set of codes is in one constant, whose comment says that it is expected and to be verified (task 8.3).

## 4. The queue names and the queue operations

- [x] 4.1 Add `QueueNames` (design D3, 0001). Verify with unit tests:
  - `SYSTEM.input()` is `dsp-ocr-input`.
  - `SYSTEM.response(id)` is `dsp-ocr-response-<id>`, 53 characters.
  - A test prefix gives `dsp-ocr-test-<run ID>-input`, and a response name of 67 characters.
  - A prefix that would make a name longer than 80 characters, or that contains `.` or a space, is rejected when `QueueNames` is created.
- [x] 4.2 Add `FakeSqs` to the test code of `common` (design D9). Verify with its own tests:
  - A received message is hidden until it is deleted or released.
  - The receive count goes up with every receive.
  - A queue created twice with the same attributes gives one URL, and with other attributes throws `QueueNameExistsException`.
  - An exception set for the next call is thrown once.
- [x] 4.3 Add `Queues` with `createInputQueue`, `createResponseQueue`, `send`, `delete`, `setVisibility`, `release` and `deleteQueue` (design D4). Verify with local tests on `FakeSqs`:
  - The shared input queue gets `VisibilityTimeout` 60, and a response queue gets no attribute.
  - A sent message has exactly the body of `MessageCodec.encode`, with no attributes and no delay.
  - A release lets the next receive return the message.
  - After `deleteQueue`, a send throws `QueueDoesNotExistException`.
- [x] 4.4 Update `docs/message-protocol.md` with the queue names, under each queue (0001). Verify: the names match `QueueNames`, and the terms are those of `docs/glossary.md`.

## 5. The receive method

- [x] 5.1 Add `Queues.receive` and `Received` (design D5, 0012). Verify with local tests on `FakeSqs`:
  - A valid done message gives `Received` with the message, the receipt handle, the SQS message ID and a receive count of 1.
  - The request asked for 20 seconds, one message and the receive count.
  - An empty queue gives an empty result.
  - These are each logged with the queue name, the SQS message ID, the error and the body, deleted, and give an empty result: the body `hello`; a done body with an unknown field; the body `null`; and a valid OCR result received as a done message.
  - A body of 10,000 characters is logged with its first 500 only.
  - A delete that fails is thrown to the caller.

## 6. S3

- [x] 6.1 Add `FakeS3` to the test code of `common` (design D9). Verify with its own tests:
  - Objects are kept by bucket and key.
  - The list paginator gets pages of a given size.
  - A missing key throws `NoSuchKeyException`.
  - `BucketAlreadyOwnedByYouException` and `BucketAlreadyExistsException` are thrown where S3 throws them.
  - An exception set for the next call is thrown once.
- [x] 6.2 Add `Storage` (design D6). Verify with local tests on `FakeS3`:
  - In `us-east-1` the create request has no configuration, and in `us-west-2` it has `locationConstraint` `us-west-2`.
  - A bucket that the account already owns is not an error.
  - A bucket of another account throws an exception that names the bucket and `s3.bucket`.
  - Upload, then `readBytes` and `open`, give the same bytes.
  - A missing key gives an empty result.
  - `deleteFolder` with a page size of 2 deletes 5 objects in 3 delete calls, keeps an object at `tasks/<ID>x/…`, and rejects a prefix that does not end with `/`.
  - An error reported for one key in the delete response fails the call.

## 7. The AWS test harness, and the AWS tests

- [x] 7.1 Add `AwsTestRun` to the test code of `common` (design D10): the run ID, `QueueNames` and the bucket name with the prefix, the record of what was created, and `close()`, which deletes in the reverse order. Verify with a local test on `FakeSqs` and `FakeS3`:
  - A test that fails after it created a queue and a bucket with an object leaves nothing in the fakes.
  - A delete that fails during `close()` is added as a suppressed exception to the test's exception, and does not replace it.
  - The other deletes still run.
- [x] 7.2 Add `AwsLeftoversCheck`, with the tag `aws-leftovers` (design D10). Verify with a local test on the fakes, with a `Sleeper` that records and does not wait:
  - No queue and no bucket with the prefix: it passes at once.
  - A queue that disappears on the second listing: it passes after one pause of 10 seconds.
  - A bucket with objects that stays for 90 seconds: it fails, with a message that lists the bucket and its objects.
- [x] 7.3 **[AWS]** Add `QueuesAwsTest`, with the cases of design D10. Verify: it passes, and its log shows the run ID and no credentials.
- [x] 7.4 **[AWS]** Add `StorageAwsTest`, with the cases of design D10. Verify: it passes, the bucket is in the region of the settings, and after the test no bucket with the run prefix is left.

## 8. Checks of the first run

- [x] 8.1 Check the retry strategy that is actually used with SDK 2.57.0: the test of task 3.1 passes on 2.57.0, and an **[AWS]** run logs `standard` with 3 attempts for the SQS client and the S3 client. Record the result in `docs/experiments/aws-environment-test.md`.
- [x] 8.2 **[AWS]** Check bucket creation in the region of the settings: the bucket of `StorageAwsTest` (task 7.4) is in that region, with no error about its location. If the settings are in `us-west-2`, run once with `us-east-1` as well, or record that only one region was checked. Record the result.
- [x] 8.3 **MOVED to `client-aws-wiring`** (`docs/roadmap.md`, item 5), because the code that reacts to expired credentials is built there (0020). Not done in this change: the profile `expired-check` was still valid when the test ran, so both calls succeeded. `AwsErrors.EXPIRED_CREDENTIALS_CODES` stays expected, not verified. Done here: the tagged test `ExpiredCredentialsAwsTest`, which runs only with `AWS_PROFILE=expired-check`. The profile stays in the credentials file until the check runs there. The original task:
  - Add the tagged test that makes one SQS call and one S3 call, and prints only the class, the code and the status of each exception.
  - Run it with `AWS_PROFILE=expired-check` after those credentials have expired.
  - Record the codes in `docs/experiments/aws-environment-test.md`, and whether the old credentials stopped working when the session ended.
  - If a code is not `ExpiredToken`, update `EXPIRED_CREDENTIALS_CODES` and the tests of task 3.3.
  - Remove the item from `docs/open-questions.md`, and update 0020's Consequences, which say that the code has to be verified.
  - Delete the profile `expired-check` from the credentials file.

  Verify: the experiment file has the codes, the open question is gone, and the local tests pass.
- [x] 8.4 **[AWS]** Verify that a receive from a deleted queue throws `QueueDoesNotExistException` (design D7), and how long after the delete. Record the result. If another exception is thrown, update `AwsErrors.isQueueMissing` and its test.
- [x] 8.5 **[AWS]** Verify that a delete with the receipt handle of the last receive works 35 seconds after the receive, past the default visibility timeout of 30 seconds (design D11). Record the result. If it fails, stop and report it with options, because it affects the order of the client's shutdown (0007).

## 9. Integration checks

- [x] 9.1 Run `mvnw.cmd clean verify` with no credentials file and no network. Verify: the build succeeds, and no AWS test runs.
- [x] 9.2 **[AWS]** Run `mvnw.cmd -Paws-tests verify` once from the start, and then `mvnw.cmd -Paws-leftovers verify`. Verify: both pass, and the check finds no queue, no bucket and no object with the prefix `dsp-ocr-test-`. If it fails, delete what it lists by hand, and find which test did not clean up.
- [x] 9.3 Scan the repository for credentials before the commit (CLAUDE.md): access key IDs (`AKIA`, `ASIA`), secret keys, session tokens, and `aws_access_key_id`, `aws_secret_access_key` and `aws_session_token` outside `.gitignore`. Verify: nothing is found. If anything is found, stop.

## Workflow follow-up

- Summarize what was implemented and why, in terms the student can explain in the exam, with references to the decisions (CLAUDE.md).
- Archive the change after review, and sync the specs.
- Then propose `client-aws-wiring` (`docs/roadmap.md`, item 5).
