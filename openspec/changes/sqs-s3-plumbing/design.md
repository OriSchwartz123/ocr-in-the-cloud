# Design

## Context

- Why this change is needed: proposal.md, "Why". What it must do: the delta specs. The client's run is not part of it; it moved to `client-aws-wiring` (proposal, P1).
- What exists today:
  - `common` has the messages and `MessageCodec` (0005, 0011), `DecodeFailure.logLine` (0012), `Settings` and `SettingsLoader`.
  - No module depends on the AWS SDK yet. The root POM imports the SDK's BOM, version 2.57.0.
- The SDK's JARs are not yet in the local Maven cache. Every SDK method named below is therefore the expected API of 2.57.0, to be checked when the code is first built (task 2.2). If one does not exist, stop and report it (0009).

## Goals / Non-Goals

**Goals:**
- The client, the manager and the worker can use the shared code as it is: thread-safe, and with no state of any one component in it.
- Every operation is tested locally, with no AWS (assignment p. 5). The AWS tests check only what a fake cannot show.
- The AWS tests never touch the system's real queues or bucket, and never leave anything behind.

**Non-Goals:**
- No change to `local-app`, `manager` or `worker`, except that their JARs now carry the SDK through `common`.
- No EC2 code, and no dependency on the SDK's EC2 artifact.
- No policy of any component for a failure: the shared code throws the SDK's exceptions to its caller, and each component decides what to do with them (for the client, 0020 in `client-aws-wiring`).

## Decisions

### D1. Classes

All in `common`, package `dsp.ocr.common`:
- `CredentialsSource`: an enum with `CREDENTIALS_FILE` and `INSTANCE_PROFILE` (0009).
- `AwsClients`: creates the `SqsClient` and the `S3Client` of a component, from its settings and its `CredentialsSource` (D2).
- `QueueNames`: a record of one prefix. `QueueNames.SYSTEM` uses `dsp-ocr`. It has `input()` and `response(UUID taskId)`, and checks the SQS rules for a name: at most 80 characters, letters, digits, `-` and `_` (0001).
- `Queues`: wraps an `SqsClient` (D4, D5). It has:
  - `createInputQueue(QueueNames)` and `createResponseQueue(QueueNames, UUID)`, each of which returns the queue URL;
  - `send(url, Message)`;
  - `receive(url, Class<?>... types)`;
  - `delete(url, receiptHandle)`;
  - `setVisibility(url, receiptHandle, seconds)` and `release(url, receiptHandle)`;
  - `deleteQueue(url)`.
- `Received`: a record of a decoded message, its receipt handle, its SQS message ID and its receive count.
- `Storage`: wraps an `S3Client` (D6). It has:
  - `createBucketIfMissing(bucket, region)`;
  - `upload(S3Location, Path)`;
  - `open(S3Location)`, an `Optional` of an input stream;
  - `readBytes(S3Location)`, an `Optional` of bytes;
  - `deleteFolder(bucket, prefix)`.
- `AwsErrors`: `isExpiredCredentials(Throwable)` and `isQueueMissing(Throwable)` (D7).

Why wrappers: every component would otherwise repeat the same SDK requests and their handling (long polling, the receive count, 0012). The wrappers are thin, and take the SDK clients in their constructors, so that the tests can give them fakes (D9).

Options considered and rejected:
- One class like `code-examples/aws-project/AWS.java`, a singleton that creates its own clients: global state, and no way to give it a fake.
- Each component calling the SDK directly: 0012 requires one receive method for every consumer, so at least that has to be shared.
- A fifth module for the AWS code: the requirement "Four modules" and 0009.

### D2. Creating the AWS clients

- Each component creates one `SqsClient` and one `S3Client`, which it shares between its threads and closes at its end. The SDK documents that its clients are thread-safe.
- Region: `Region.of(settings.awsRegion())`, and nothing else (0009).
- Credentials, one source per component (0009, "The source of the credentials in the code"):
  - `CREDENTIALS_FILE` → `ProfileCredentialsProvider.create()`. This reads the standard credentials file, with the profile `default` unless `AWS_PROFILE` names another one.
  - `INSTANCE_PROFILE` → `InstanceProfileCredentialsProvider.create()`.
  - The local application and the AWS tests always use the first. The manager and the worker use the second by default, and the first with `credentials=profile` when they are run locally (0009). Reading that argument is added in `worker-loop` and `manager-core`; this change only takes the source as a parameter.
  - There is no chain. A missing source fails at the first call, with the SDK's error, which names the provider. The component turns it into its own clear message.
- Retries (0020, "The retry strategy of every component"): `.overrideConfiguration(o -> o.retryStrategy(RetryMode.STANDARD))`, for every component, with no number of attempts, so the default of `standard` applies: three in total.
- Tests: a package-private overload takes the same settings and a function that changes the builder. It is used only by the test that counts attempts (D9), with an endpoint on the local computer and `AnonymousCredentialsProvider`. No key is ever written, not even a made-up one.
- Options considered and rejected:
  - The default chain, or a chain of the two sources: rejected in 0009.
  - `retryPolicy(RetryMode.STANDARD)`: the older method, which the SDK marks as deprecated in favor of `retryStrategy`.
  - A number of attempts set by us: rejected in 0020.

### D3. The queue names (0001)

- Product: `dsp-ocr-input` and `dsp-ocr-response-<task ID>`.
- AWS tests: `new QueueNames("dsp-ocr-test-" + runId)`, where the run ID is 8 hex characters taken from a random UUID (P4).
- Every class that needs a queue name gets a `QueueNames`, and none has a name of its own.
- Options considered and rejected: in 0001.

### D4. The queue operations

- `createInputQueue`:
  - It calls `createQueue` with the name `names.input()` and the attribute `VisibilityTimeout` = `60` (0007).
  - It uses the queue URL in the response. `code-examples/SendReceiveMessages.java` calls `getQueueUrl` after it creates the queue, which is one call too many, because `createQueue` already returns the URL.
  - Creating a queue that exists with the same attributes returns its URL. Different attributes throw `QueueNameExistsException`, which reaches the caller.
- `createResponseQueue`: `createQueue` with the name `names.response(taskId)` and no attribute, so the default of 30 seconds applies (0007).
- `send`: `sendMessage` with the body from `MessageCodec.encode`, with no delay and no attributes. The example's `delaySeconds(5)` is not copied.
- `delete`: `deleteMessage` with the receipt handle.
- `setVisibility` / `release`: `changeMessageVisibility` with the given number of seconds, or with 0 (0007).
- `deleteQueue`: `deleteQueue`. The manager and the worker will use `AwsErrors.isQueueMissing` to ignore a queue that is already deleted (0008).
- The worker queue and the results queue get their own `create` methods in the changes that create them (`manager-core`).
- Options considered and rejected:
  - One general `create(name, attributes)` for every caller: each caller would have to know the timeouts of 0007; with one method per queue they are in one place.
  - Batches (`sendMessageBatch`, more than one message per receive): listed in `docs/improvements.md`.

### D5. The receive method (0007, 0012)

- One call of `receiveMessage` with `waitTimeSeconds(20)`, `maxNumberOfMessages(1)`, and the system attribute `ApproximateReceiveCount`. In 2.57.0 this is expected to be `messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)`; the older `attributeNames` is deprecated (task 2.2).
- No message: an empty `Optional`.
- One message:
  - It is decoded with `MessageCodec.decodeOneOf(body, types)`.
  - On a `MessageFormatException`, the method logs `DecodeFailure.logLine(queueName, messageId, error, body)` at level error, deletes the message, and returns an empty `Optional` (0012). The queue name is the last part of the queue URL.
  - Otherwise it returns `Received`.
  - The receive count is read, and is not checked here. The check against 3 is the worker's work (0007), and 0012 comes first: a message that fails to decode is deleted whatever its count.
- An SDK failure, of the receive or of the delete, is thrown to the caller. Every consumer has its own loop, and its own policy for a failed round (for the client, 0020).
- Checking that a done message has the client's own task ID (0012, "A done message of another task") belongs to the client, in `client-aws-wiring`: the method does not know which task ID a consumer expects.
- Options considered and rejected:
  - Throwing a decode failure to the caller: every consumer would repeat the log and the delete.
  - A method that runs the whole loop and calls back the consumer: the loops differ (the client's waiting loop, the worker's threads, the manager's two queues), and each component must be able to stop on its own conditions.

### D6. The S3 operations

- `createBucketIfMissing(bucket, region)`:
  - It calls `createBucket`. In `us-east-1` it sends no `CreateBucketConfiguration`. In every other region it sends `locationConstraint(region)`.
  - `BucketAlreadyOwnedByYouException` means that the bucket is already there, and is not an error. In `us-east-1`, S3 answers success for a bucket that the account already owns.
  - `BucketAlreadyExistsException` (the name belongs to another account) is thrown as an exception whose message names the bucket and `s3.bucket`.
  - After a create, it waits until the bucket exists, with `S3Waiter.builder().client(s3).build().waitUntilBucketExists(...)`, as `code-examples/aws-project/AWS.java` does with `s3.waiter()`. The waiter is created from the client, so it works with a fake client too.
- `upload`: `putObject` with `RequestBody.fromFile(path)`, as in `code-examples/S3ObjectOperations.java`, which uses `RequestBody.fromByteBuffer`.
- `open`: `getObject`, which returns the response stream. `NoSuchKeyException` gives an empty `Optional`. The caller closes the stream.
- `readBytes`: `getObjectAsBytes`. `NoSuchKeyException` gives an empty `Optional`.
- `deleteFolder(bucket, prefix)`:
  - The prefix must end with `/`, so that `tasks/<ID>` never matches another folder.
  - It reads the keys with `listObjectsV2Paginator`, as in the examples, and deletes each page of up to 1,000 keys with one `deleteObjects` call.
  - An error that S3 reports for a key in the response is thrown as a failure of the call.
- Decoding the bytes of a text is the client's work (0018, `client-aws-wiring`): `Storage` returns bytes and streams only.
- Options considered and rejected:
  - `headBucket` before the create: two calls in every run, and its answer 403 (another account) or 404 has to be read.
  - Deleting with one `deleteObject` per key, as the examples do: a call per object, so N + 2 calls for a task of N lines. One call per 1,000 keys does the same work.
  - Catching `S3Exception` and only printing it, as `AWS.java` does: it hides the failure from the caller.

### D7. Recognizing errors

- `AwsErrors.isExpiredCredentials(t)` walks `t` and its causes. It returns true for an `AwsServiceException` whose `awsErrorDetails().errorCode()` is in the set `EXPIRED_CREDENTIALS_CODES`, which is `{"ExpiredToken"}`.
  - This value is expected, not verified (0020, `docs/open-questions.md`).
  - It is in one place, and its test is written against that place. Task 8.3 checks the real codes of SQS and of S3, and updates the set and its test if a code is different.
- `AwsErrors.isQueueMissing(t)` returns true for the SDK's `QueueDoesNotExistException`, a modeled exception of SQS, so no error string is guessed (0020, "A response queue that no longer exists"). Task 8.4 checks on AWS that a receive from a deleted queue throws it.
- Options considered and rejected:
  - Matching the text of the error message: it can change between versions, and it is not meant for code.
  - Recognizing expired credentials by the HTTP status (400 or 403): other errors share these statuses.

### D8. The patterns of `code-examples/`, and where this design differs

- Followed:
  - `SqsClient.builder().region(...).build()`, the request builders, `createQueue`, `sendMessage`, `receiveMessage` and `deleteMessage` (`SendReceiveMessages.java`).
  - `putObject` with a `RequestBody`, `getObject`, the list paginator, and the bucket waiter (`S3ObjectOperations.java`, `AWS.java`).
- Different, each because of a decision:
  - The region: the examples hard-code `US_WEST_2` and `US_EAST_1`, and use two regions in one class. Here the region comes only from the settings, and there is one region (0009).
  - The bucket name, the AMI and the queue names are hard-coded in the examples. Here they come from the settings and from `QueueNames` (0001).
  - `locationConstraint` is always sent in the examples, and that fails in `us-east-1` (D6).
  - `AWS.java` catches `S3Exception` and only prints it. That conflicts with 0020, which needs the failure (D6).
  - `aws-project/pom.xml` uses SDK 2.18.16 and a dependency on SDK v1. Both were already rejected in 0009, and are not used.
  - The examples set no credentials and no retry strategy. Here both are set explicitly (0009, 0020).

### D9. Local tests (P2)

- In the test code of `common`:
  - `FakeSqs implements SqsClient` and `FakeS3 implements S3Client`. They keep everything in memory, and implement only the methods that `Queues`, `Storage` and the waiter call. The SDK's default methods throw `UnsupportedOperationException` for everything else, so a call that a fake does not support fails loudly.
  - `FakeSqs`:
    - It records the attributes of each queue.
    - It hides a received message until it is deleted, released, or made visible by the test.
    - It counts the receives.
    - It can be told to throw a given exception on the next call of a given method.
  - `FakeS3`:
    - It returns pages of a given size, so that the page boundary of `deleteFolder` is tested with a few objects.
    - It throws `NoSuchKeyException`, `BucketAlreadyOwnedByYouException` and `BucketAlreadyExistsException` where S3 does.
    - It can be told to throw on the next call.
- The test of the retry strategy:
  - It creates real clients with `AwsClients`, for both sources, pointed at a port on `127.0.0.1` where nothing listens, with `AnonymousCredentialsProvider`. An `ExecutionInterceptor` counts `beforeTransmission`.
  - It expects exactly 3 attempts and then an exception.
  - It also reads `serviceClientConfiguration().overrideConfiguration().retryStrategy()`, and expects `standard` with 3 attempts.
  - No AWS and no internet are involved.
- The test of the credentials source reads the provider that each client was built with, from its configuration: a profile provider for `CREDENTIALS_FILE`, and an instance profile provider for `INSTANCE_PROFILE`, and no chain. It makes no call.
- `client-aws-wiring` will use the same fakes from `local-app`, through the test JAR of `common`. That is set up in that change, when it is first needed.
- Options considered and rejected: in P2.

### D10. AWS tests (P3, P4)

- Separation (P3):
  - In the root POM, surefire has `<excludedGroups>aws,aws-leftovers</excludedGroups>`.
  - The profile `aws-tests` sets `groups` to `aws` and clears `excludedGroups`. The profile `aws-leftovers` does the same for `aws-leftovers`.
  - Both profiles pass `-Dsettings.file=${maven.multiModuleProjectDirectory}/config/app.properties`, because the tests run in the module's folder.
- `AwsTestRun`, in the test code of `common`:
  - It loads the settings from that file, and uses only `aws.region` from them. It creates the clients with `AwsClients` and `CREDENTIALS_FILE`, so the credentials come from the standard file.
  - It generates the run ID, and builds `QueueNames` with `dsp-ocr-test-<run ID>` and the bucket name `dsp-ocr-test-<run ID>` (P4).
  - It records every queue and bucket that a test creates.
  - `close()`, from `@AfterEach` or `@AfterAll`, deletes them in the reverse order: every object of the bucket, then the bucket, then the queues. A failure of one delete does not stop the others. Each failure of the cleanup is added as a suppressed exception, so the failure of the test itself is never hidden.
  - It logs the run ID and the configured retry strategy, and never a credential.
- `QueuesAwsTest`:
  - Creating the input queue twice returns one URL, with a visibility timeout of 60, and a response queue has 30.
  - Sending and receiving through `receive` gives an equal message.
  - An empty receive takes about 20 seconds.
  - The receive count is 1, and after a release it is 2.
  - An extension keeps the message hidden past its first timeout.
  - A body `hello` is deleted on its first receive.
  - A delete still works with the receipt handle of the last receive 35 seconds later, past the default timeout of 30 (task 8.5).
  - A receive from a deleted queue throws `QueueDoesNotExistException` (task 8.4).
- `StorageAwsTest`:
  - The bucket is created in the region of the settings, and creating it again is not an error.
  - Upload, `readBytes` and `open` give the same bytes.
  - A missing key gives an empty result.
  - `deleteFolder` on 1,005 objects leaves none, which crosses the page of 1,000. An object outside the prefix is kept.
- `AwsLeftoversCheck` (tag `aws-leftovers`):
  - It lists the queues with `listQueues(queueNamePrefix = "dsp-ocr-test-")`, and the buckets whose name starts with `dsp-ocr-test-`, with the objects in each.
  - SQS can still list a queue for up to 60 seconds after it is deleted, so the check repeats the listing every 10 seconds for up to 90 seconds before it fails. It then lists what it found.
- Options considered and rejected: in P3 and P4. In addition:
  - A cleanup only at the end of the whole run: one failed class could leave the resources of the others.
  - Relying only on the leftovers check: it finds leftovers, but does not remove them.

### D11. The checks of the first run

These are tasks, not facts (group 8 of tasks.md):
- The names of the SDK methods in 2.57.0 (task 2.2).
- The retry strategy that is actually used: the test of D9 runs on 2.57.0, and the AWS tests log it too.
- The error code of expired credentials, for SQS and for S3 (task 8.3). Expired credentials are needed, and the credentials still come only from the standard file:
  1. Before a session ends, the student copies the `[default]` profile into a new profile, `[expired-check]`, in the same `~/.aws/credentials` file. This is done by hand, outside the repository.
  2. After those credentials have expired, the student runs one tagged test with `AWS_PROFILE=expired-check` in the shell. That is the name of a profile, not a key.
  3. The test makes one SQS call and one S3 call, and prints only the exception class, the error code and the HTTP status of each.
  4. The output is read before it is recorded. The result goes to `docs/experiments/aws-environment-test.md`: the codes, and whether the old credentials stopped working when the session ended or only later.
  5. Then the profile is deleted from the file.
- `QueueDoesNotExistException` on a deleted queue (task 8.4), and a delete after the visibility timeout (task 8.5). The second matters to the client, which may take longer than 30 seconds to build the HTML before it deletes its done message (0007).

### Failure cases

The shared code has no policy of its own. It throws, and the caller decides. What it guarantees in each case:
- A component dies in the middle of a call:
  - A message that was received but not deleted returns to its queue after its visibility timeout (0007).
  - A message that fails to decode is deleted before the method returns. If the component dies between the receive and the delete, the message returns, and is deleted on its next receive.
  - A `deleteFolder` that stops in the middle leaves part of the folder. A second call deletes the rest, and the cleanup script deletes what is left (0008).
- A call stalls:
  - The SDK's HTTP client has a socket timeout of 30 seconds by default, which is longer than the 20 seconds of long polling, so a normal long poll is not cut off.
  - A call that stalls past the timeout fails, and is retried by `standard`.
- The communication breaks: each call is retried by the SDK, three attempts in total, and then the exception reaches the caller.
- Expired credentials, and a queue that no longer exists: recognized by `AwsErrors` (D7), so that a caller can tell them apart from a network failure.
- An AWS test that fails, or a run that is stopped: `AwsTestRun.close()` deletes what the test created; if the run is killed before that, the leftovers check finds and lists it.

### Scalability and threads

- `Queues`, `Storage` and `AwsClients` keep no state except the SDK clients, which are thread-safe. The threads of the manager and the worker can share one instance in later changes. `MessageCodec` is already shared (`project-skeleton`).
- One message per receive, and one call per send (`docs/improvements.md` lists batches).
- The cost per client does not depend on the number of clients: each client has its own response queue (0001), and only that client receives from it.
- `deleteFolder` makes 2 × ceil(N / 1,000) calls for N objects.

## Risks / Trade-offs

- [The names of SDK methods in 2.57.0 differ from those expected here] → task 2.2 checks them at the first build. If a method is missing, stop and report it (0009).
- [`EXPIRED_CREDENTIALS_CODES` is wrong, so expired credentials look like any other failure] → one place, verified in task 8.3. Every caller that logs a failure should log the error code too, so that the real code shows in the log.
- [The JARs grow: `sqs`, `s3`, and their HTTP clients, Apache and Netty, are in all three] → about 10–15 MB more per JAR, which is acceptable. Netty is not used by the synchronous clients. Leaving it out is possible later, but needs its own test that the JARs still run.
- [A new queue is not ready for a moment after it is created] → a failure is retried by the SDK. The AWS test sends at once after the create, and so shows whether this happens.
- [ListQueues still shows a queue that was just deleted] → the leftovers check repeats for up to 90 seconds (D10).
- [The manager or the worker started on EC2 with `credentials=profile` by mistake] → user-data never passes the argument (0009), so the default, `INSTANCE_PROFILE`, applies there. If it were passed, the first call would fail at once, because an instance has no credentials file.

## Migration Plan

- Nothing is deployed yet. To roll back:
  - Remove the new classes and tests.
  - Remove the SDK dependencies from `common`, and the surefire configuration and the profiles from the root POM.
- Before any run of the AWS tests, `config/app.properties` must hold the real region. The AWS tests do not use its bucket (P4).
