# Proposal

## Why

No component talks to AWS yet. The client, the manager and the worker will all send and receive SQS messages and read and write S3 objects, and 0012 requires one receive method for every consumer. This is item 4 of `docs/roadmap.md`. It builds that shared code once, in `common`, and tests it against the real SQS and S3. Connecting the client to it is item 5, `client-aws-wiring` (P1).

## What Changes

- In `common`, the AWS clients:
  - One place that creates the SQS and S3 clients of every component.
  - The region comes from the settings (0009).
  - The credentials come from one source per component (0009, "The source of the credentials in the code"): the credentials file for the client and the tests; for the manager and the worker, `LabInstanceProfile` by default, or the credentials file when they are run locally. The startup argument that chooses between the two (`credentials`) is added to the manager and the worker in `worker-loop` and `manager-core`.
  - The retry strategy `RetryMode.STANDARD` is set explicitly for every component (0020, "The retry strategy of every component").
- In `common`, the queues:
  - The queue names, with the fixed prefix `dsp-ocr` (0001, "The names of the queues").
  - Creating the shared input queue with a visibility timeout of 60 seconds, and a response queue with the default (0007). Deleting a queue.
  - Sending a message as its JSON body (0005).
  - Deleting a message.
  - Extending a message's visibility timeout, and releasing a message (a timeout of 0) (0007).
- In `common`, one receive method used by every consumer (0007, 0012):
  - It receives one message, with long polling of 20 seconds, and requests the receive count.
  - It decodes the message as one of the types that its queue carries.
  - A message that fails to decode is logged and deleted, and nothing is returned for it.
- In `common`, S3:
  - Creating the bucket if it does not exist, in the region from the settings (0006).
  - Uploading a file, and reading an object as a stream or as bytes. A missing key gives an empty result.
  - Deleting every object of a task folder (0006).
- In `common`, recognizing two errors: expired credentials (0020) and a queue that does not exist (0020, "A response queue that no longer exists").
- Tests:
  - Local tests, with fakes of the SDK's clients. They need no AWS and no credentials (P2).
  - Tests against AWS, which run only when asked for (P3). Every queue, bucket and object that they create has a name that starts with a prefix unique to the run (P4), and is deleted when the test ends, also when the test fails.
  - A check against AWS that nothing with the test prefix is left.
- Checks in the first run, written as tasks, not as facts:
  - The retry strategy that each client actually uses with SDK 2.57.0.
  - The error code that SQS and S3 return for expired credentials.
  - The exception for a receive from a deleted queue.
  - A delete with a receipt handle after the visibility timeout has passed.

## Capabilities

### New Capabilities

None. Every requirement fits a capability that already exists.

### Modified Capabilities

- `message-protocol`: the queue names, creating the queues with their visibility timeouts, the one receive method (long polling, the receive count, and the handling of a message that fails to decode), and extending and releasing a message.
- `storage-layout`: creating the bucket, and deleting a task folder.
- `system-settings`: every AWS client uses the region from the settings, and the one source of credentials of its component.
- `build-and-packaging`: the SDK's SQS and S3 artifacts as dependencies of `common`. The normal build's tests make no call to AWS. The AWS tests run only on request, and leave nothing behind. This changes the requirement "The build does not need the language data or the internet in tests".

## Decisions and open questions

- Implements:
  - 0001: the queue names.
  - 0005: messages are sent as their JSON body.
  - 0006: the bucket and deleting a task folder.
  - 0007: the visibility timeouts, extending and releasing, long polling and the receive count.
  - 0009: the region, the source of the credentials, and SDK 2.57.0.
  - 0012: the receive method.
  - 0020: the retry strategy of every component, and recognizing expired credentials and a queue that does not exist.
- The student's answers to the questions of this proposal:
  - The design questions are recorded in `docs/decisions/`:
    - Q2 (the queue names): 0001, "The names of the queues".
    - Q3 (one source of credentials per component, with no chain): 0009, "The source of the credentials in the code".
    - Q4 (one retry strategy for every component): 0020, "The retry strategy of every component".
    - Q5 (expired credentials stop the HTML build): 0020, "Expired credentials while the texts are read".
    - Q6 (`terminate` is sent at the end, whatever failed, except after expired credentials): 0020, "`terminate` after any failure".
    - Q7 (a deleted response queue stops the client): 0020, "A response queue that no longer exists".
    - Q8 (a done message of another task is logged and deleted): 0012, "A done message of another task".
    - Q9 (`tasks/<task ID>/input.txt`): 0006, "The key of the input file".
    - Q10 (a missing summary file gets the message of a broken summary file): 0020, "A summary file that does not exist".
  - Q5–Q10 are about the client, so `client-aws-wiring` implements them (`docs/roadmap.md`, item 5). This change implements Q2, Q3 and Q4, and the recognition of a missing queue that Q7 needs.
  - The process questions, Q1 and Q11–Q13, are recorded below as P1–P4.
- Does not close "The error code that SQS and S3 return for expired credentials" (Verify in the lab or in the documentation): its check, task 8.3, moved to `client-aws-wiring` (`docs/roadmap.md`, item 5), because the credentials that were meant to be expired were still valid.
- How the manager and the worker are run locally against the real SQS and S3, since by Q3 they would take credentials only from `LabInstanceProfile`: raised as an open question after Q3, and decided in 0009 ("The source of the credentials in the code"): a startup argument `credentials`, `instance` by default or `profile` for a local run. This change is not affected: its AWS tests run with the source of the client.
- No open question is left in this change.
- Points where `code-examples/` conflicts with a decision. The decision is followed in each one (design D8):
  - The bucket's location constraint, which fails in `us-east-1`.
  - Hard-coded regions, names and AMI.
  - An `S3Exception` that is caught and only printed.
  - SDK 2.18.16 and SDK v1 in `aws-project/pom.xml`. 0009 already rejected them.

### P1. The change is split: the client is connected in `client-aws-wiring` (Q1)

- Context: roadmap item 4 held three parts:
  - A: the shared SQS and S3 code in `common`.
  - B: the client's run and its failure policy, with the items carried over from `local-app-local`.
  - C: the tests against AWS.

  Together they were about a third larger than `local-app-local`.
- Decision:
  - This change builds part A and its tests, local and against AWS, with the leftovers check.
  - Part B, with its own AWS tests, is a new change, `client-aws-wiring`, added to `docs/roadmap.md` as item 5. The items after it are renumbered.
  - The answers to Q5–Q10 are recorded in the decisions now, and `client-aws-wiring` implements them.
- Why: two smaller reviews, and the shared code reaches AWS and is checked there before anything is built on it.
- Options considered and rejected: one change with all three parts, in which the shared code would get its first user in the same change, the reason of `local-app-local` P2. It was rejected because of the size of the review.
- Consequences:
  - Until `client-aws-wiring`, only tests reach the shared code, and `LocalApplication.run` does not change.
  - The `local-application` spec does not change in this change.

### P2. The local tests use fakes of the SDK's clients (Q11)

- Decision: the test code of `common` has `FakeSqs implements SqsClient` and `FakeS3 implements S3Client`, which keep queues and objects in memory. They implement only the methods that the code calls; every other method keeps the SDK's default, which throws.
- Why:
  - No new dependency.
  - The code under test is the code that runs on AWS, down to the SDK requests.
  - The carried-over test of `client-aws-wiring` ("a fake S3 client that throws an SDK exception") is exactly this.
- Options considered and rejected:
  - Interfaces of our own with fakes: one more layer, whose SDK implementation would be tested only on AWS.
  - Mockito: a new test dependency (0011), and mocks check calls rather than behavior.
  - LocalStack or ElasticMQ: Docker or another process in every build.
- Consequences: the fakes do not reproduce the timing of the visibility timeout or the real receive count; the AWS tests cover those.

### P3. The AWS tests are kept apart by a JUnit tag (Q12)

- Decision:
  - Every AWS test class has the tag `aws`. In the root POM, surefire excludes it by default, so `mvnw clean verify` runs none of them and needs no credentials.
  - The Maven profile `aws-tests` runs only the tagged tests: `mvnw -Paws-tests verify`.
  - The tag and profile `aws-leftovers` run only the leftovers check.
- Why: no new plugin, and the setup is in one place.
- Options considered and rejected:
  - `maven-failsafe-plugin`: a new build plugin, which would extend 0011, and it would still need a profile to stay out of the normal build.
  - A guard on each class (`@EnabledIfSystemProperty`): a class that forgets it runs against AWS in the normal build.
- Consequences: the AWS tests sit in the same folders as the other tests, and only the tag keeps them apart.

### P4. The AWS tests use a bucket of their own (Q13)

- Decision:
  - Each run uses the prefix `dsp-ocr-test-<run ID>`, with a run ID that is new in every run. Its queues are named with it, through the same names class as the product (0001).
  - The run creates its own bucket, `dsp-ocr-test-<run ID>`, and deletes it with its objects at the end.
  - Only `aws.region` is taken from `config/app.properties`. The bucket of `s3.bucket` is not used.
- Why:
  - Every resource of a test carries the prefix, the bucket included, so the leftovers check can find all of them.
  - Creating the bucket is really tested, in every run.
  - Nothing touches the system's bucket or its queues.
- Options considered and rejected: the system's bucket with test task folders. The objects' prefix would not be the run's prefix, creating the bucket would be tested only the first time, and a leftover would sit next to real task folders.
- Consequences: a bucket is created and deleted in every run, which takes seconds.

## Out of scope

- The client's run, and everything carried over from `local-app-local`. Both are in `client-aws-wiring` (P1):
  - The S3 text reader and opening the summary file.
  - The new task message, the waiting loop, the HTML from S3, and the cleanup and `terminate`.
  - The client's failure policy and messages (0020).
  - The key of the input file (0006, Q9).
- EC2 and tags: no call to EC2. These belong to `ec2-deployment` and `scaling-and-lifecycle`.
- The worker queue and the results queue, the heartbeats that extend the visibility timeout, and the use of the receive method in the loops of the manager and the worker. They belong to `worker-loop` and `manager-core`. This change provides the methods and tests them on their own.
- Reading the `credentials` argument of the manager and the worker (0009). It belongs to `worker-loop` and `manager-core`.
- The send time of a message, needed for the rule about `terminate` in 0008. It belongs to `manager-core`.
- Sending and receiving several messages in one call (`docs/improvements.md`).
- The other items under "Verify in the lab or in the documentation": the size limit of an SQS message, and a limit on the number of queues.
- The cleanup script (`cleanup-script`).

## Impact

- `pom.xml`, `common/pom.xml`:
  - The SDK artifacts `sqs` and `s3`, version 2.57.0 from the BOM that is already there.
  - The surefire configuration that excludes the tagged tests, and the profiles `aws-tests` and `aws-leftovers` (P3).
- `common/src/main/java/dsp/ocr/common/`: new classes for the AWS clients, the queue names, the queues, the receive method, S3, and recognizing errors (design D1).
- `common/src/test/java/dsp/ocr/common/`: the fakes, local tests, the AWS test harness, the AWS tests and the leftovers check.
- `local-app`, `manager`, `worker`: no change. They get the SDK through `common`, so their JARs grow.
- `docs/`:
  - `docs/message-protocol.md`: the queue names.
  - `docs/experiments/aws-environment-test.md`: the results of the checks.
  - `docs/open-questions.md`: the item about the error code is removed after its check.
  - `docs/decisions/` (0001, 0006, 0009, 0012, 0020), `docs/decisions/README.md`, `docs/roadmap.md` and `docs/open-questions.md` are already updated with the answers to Q1–Q13.
- Runtime: the AWS tests make calls to SQS and S3 with the credentials of the standard file and the region of the settings. No credentials in code, settings, commands or logs.
