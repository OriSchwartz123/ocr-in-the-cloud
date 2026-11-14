# Proposal

## Why

The client validates its arguments and settings and builds the HTML from a local folder, but it makes no call to AWS: `LocalApplication.run` stops after the settings. The shared SQS and S3 code now exists and was tested against AWS (`sqs-s3-plumbing`). This is item 5 of `docs/roadmap.md`: connect the client to SQS and S3, with the failure policy of 0020, so that it can submit a task, wait for its done message, build the HTML from S3 and clean up. EC2 is not part of it.

## What Changes

- The client's run against SQS and S3, in the order of `docs/architecture.md` (client, Startup and Shutdown), without the EC2 steps:
  - Generating the task ID (0005).
  - Creating the bucket of `s3.bucket` and the shared input queue if they do not exist (0001, 0006).
  - Uploading the input file, unchanged, to `tasks/<task ID>/input.txt` (0006, "The key of the input file").
  - Creating the response queue `dsp-ocr-response-<task ID>` (0001).
  - Creating and sending the new task message (0005; `local-app-local` proposal, P2).
  - The waiting loop on the response queue, with the shared receive method (0007, 0012). A done message of another task is logged and deleted (0012, "A done message of another task").
  - Opening the summary file at the location in the done message, and building the HTML with `HtmlOutput.build` (0018, 0019).
  - After a successful build: deleting the done message, then the response queue, then the task folder (0007, 0006).
  - If `terminate` was given: sending the `terminate` message, with the task ID as the client ID, to the shared input queue (0005, 0008). If the client does not have the queue's URL, it looks it up by name and never creates the queue; if the queue does not exist, `terminate` is not sent (0020). Tagging the managers is EC2, and is not part of this change.
- The S3 implementation of `TextReader` (0018, 0020):
  - A key that does not exist gives an empty result (`text missing`).
  - The bytes are decoded with a UTF-8 decoder that reports invalid bytes (`text unreadable`), never with `new String(bytes, UTF_8)`.
  - Every other failure, SDK exceptions included, becomes an `IOException` (`text unreadable`), so that it does not stop the build. Expired credentials are the one exception: they stop the build (0020, "Expired credentials while the texts are read").
- The client's failure policy (0020):
  - A failed step stops the client with a message that names the step and what it left in AWS, and exit status 1.
  - A failed HTML build leaves the done message, the response queue and the task folder, with different messages for a broken summary file and for a file that could not be read or written.
  - A summary file that does not exist, or is not valid UTF-8, gets the message of a broken summary file, which names the bucket and the key.
  - A failed round of the waiting loop is logged, and the next round starts after 20 seconds.
  - A response queue that no longer exists stops the waiting loop.
  - Expired credentials stop the client with their own message, with no retry and nothing more sent.
  - `terminate`, if given, is sent at the end whatever failed, except after expired credentials.
- Tests:
  - Local tests of every step and every failure, with `FakeSqs` and `FakeS3` from the test code of `common` (`sqs-s3-plumbing`, design D9).
  - Tests against AWS, by the rules of `sqs-s3-plumbing` (P3, P4): only with `mvnw -Paws-tests verify`, a prefix unique to each run, everything deleted also when a test fails, and the leftovers check at the end. Since there is no manager yet, a thread of the test plays the manager: it receives the new task message, writes a summary file and texts, and sends the done message.
- A check of the credentials before the first call to AWS: with none, the client stops with a message that names the profile (0009).
- In `common`, looking up a queue URL by its name, for `terminate` (0020).
- The check of the error code of expired credentials, moved from `sqs-s3-plumbing` (task 8.3), with a run of the client against the expired profile (P2). It runs only when the student says that the credentials of the profile `expired-check` have expired.

## Capabilities

### New Capabilities

None. Every requirement fits a capability that already exists.

### Modified Capabilities

- `local-application`: the client's run against SQS and S3, the waiting loop, the HTML from S3, the cleanup, `terminate`, and the failure policy of 0020.
- `storage-layout`: the key of the input file.

## Decisions and open questions

- Implements:
  - 0001: creating the shared input queue and the response queue, and deleting the response queue.
  - 0005: the task ID, and the new task, done and `terminate` messages.
  - 0006: creating the bucket, the key of the input file, and deleting the task folder.
  - 0007: the order of the client's shutdown (the done message is deleted only after the HTML is built), and long polling.
  - 0008: sending the `terminate` message only. Not the tags (see below).
  - 0012: a message that fails to decode, and a done message of another task.
  - 0018: the S3 text reader and the summary file from S3.
  - 0019: the output file, unchanged from `local-app-local`.
  - 0020: the client's failure policy, every section that concerns the client.
- Closes from `docs/open-questions.md`, only when the gated task runs: "The error code that SQS and S3 return for expired credentials" (Verify in the lab or in the documentation).
- The items of `docs/roadmap.md`, item 5, "Closed by 0020", are already removed from `docs/open-questions.md`. This change implements them.
- The student's answers to the questions of this proposal:
  - The design questions are recorded in `docs/decisions/`:
    - Q1 (the client ID of `terminate` is the task ID): 0005, "The client ID".
    - Q2 (a check of the credentials before the first call; with none, a message that names the profile, no call and no `terminate`): 0009, "No credentials at the client's startup".
    - Q3 (a summary file that is not valid UTF-8 gets the message of a broken summary file, with the bucket and the key and no line): 0020, "A summary file that is not valid UTF-8".
    - Q6 (with no URL of the shared input queue, look it up with `GetQueueUrl` and never create it; if it does not exist, `terminate` is not sent, and that is logged): 0020, "`terminate` when the URL of the shared input queue is not known".
  - The process questions, Q4 and Q5, are recorded below as P1 and P2.
  - The change of the requirement "An unusable summary file stops the client" (a missing summary file names the bucket and the key, not a line) was approved by the student.
- `terminate` in 0008 is two things: a message to the shared input queue, and a tag "marked for shutdown" on every manager instance. This change implements only the message. The tags are EC2, and are out of scope. `docs/roadmap.md` lists them in item 10 (`scaling-and-lifecycle`): the tag is part of the manager's lifecycle (0008), written by the client and read by the manager in its heartbeat thread. Item 9 (`ec2-deployment`) launches instances and does not shut them down.
- No open question is left in this change.

### P1. Two cases of the client are tested against AWS (Q4)

- Context: every case of the specs is tested locally with the fakes. The AWS tests of `sqs-s3-plumbing` checked only what a fake cannot show. A thread of the test plays the manager, as the student asked.
- Decision:
  - Two runs of the client against AWS:
    1. A successful run with `terminate`: the input file is in S3 unchanged, the new task message has the right fields, the HTML is right (including a text in Hebrew), and afterwards the done message, the response queue and the task folder are gone and a `terminate` message is in the input queue.
    2. A broken summary file: exit status 1, the response queue, the task folder and the done message are still there, and `terminate` is still sent.
  - The client runs against AWS only with the prefix of the test run (`dsp-ocr-test-<run ID>`), never with the system's queue `dsp-ocr-input` or the bucket of `s3.bucket`.
  - Looking up a queue URL by name (Q6) is new shared code, so `QueuesAwsTest` checks what it returns for an existing queue and what it throws for a missing one, by the rule of `sqs-s3-plumbing` that every SQS operation of the shared code is checked against AWS.
- Why: a deleted queue was already checked against AWS at the level of the shared code (`sqs-s3-plumbing`, task 8.4), and a done message of another task is logic that does not depend on AWS. A new task message in the real shared input queue would wait there with no manager, and would be received by the first manager of `manager-core`.
- Options considered and rejected:
  - Also a response queue deleted while the client waits, and a done message of another task: they add AWS runs for what the local tests and task 8.4 already show.
  - Every case of the specs, also against AWS: the longest runs, for no case that a fake cannot show.

### P2. The gated check of expired credentials also runs the client (Q5)

- Decision: the check, moved from `sqs-s3-plumbing` (task 8.3), runs `ExpiredCredentialsAwsTest` and, in the same run, a tagged test of `local-app` that is enabled only with `AWS_PROFILE=expired-check`. That test runs the client with the prefix of a test run, and checks its message of expired credentials, exit status 1, and that nothing was created and nothing was sent. Both run only when the student says that the credentials have expired.
- Why: it shows that the client recognizes the real error, not only the fake one of the local tests. The test prefix means that if the credentials were still valid, nothing real is touched, and the run's cleanup deletes what was created.
- Options considered and rejected: only `ExpiredCredentialsAwsTest`, as moved: it shows the codes, but not that the client acts on them.

## Out of scope

- EC2 and tags: launching a manager, counting instances, checking for an available manager, the client's safety net, and tagging the managers after `terminate` (`scaling-and-lifecycle`). No call to EC2, and no dependency on the SDK's EC2 artifact.
- Running the client JAR by hand against the real system. With no manager, it would wait forever, and its new task message would stay in `dsp-ocr-input` (P1). The first full run is in `local-integration`.
- The manager's side of every message: receiving the new task, the keys of the summary file and the texts (0006: set in `manager-core` and `worker-loop`), and the done message.
- A timeout of the waiting loop (0008 rejects a fixed one; the proportional one is in `docs/improvements.md`), and resuming a client that crashed (0020, `docs/improvements.md`).
- The open question about an input path with characters that are not allowed on Windows (`docs/open-questions.md`, Local application). It is code of `project-skeleton`, and not part of item 5.
- The cleanup script (`cleanup-script`).

## Impact

- `local-app/src/main/java/dsp/ocr/localapp/`:
  - `LocalApplication.run`: creates the AWS clients after the settings, and runs the task (design D1).
  - New classes for the run of a task, the S3 text reader, and the client's failure messages (design D1).
- `local-app/src/test/java/dsp/ocr/localapp/`: local tests on the fakes, and the AWS tests with the thread that plays the manager.
- `common`:
  - `Queues`: looking up a queue URL by its name (Q6), and `AwsClients`: checking that the credentials provider has credentials (Q2).
  - The test JAR of `common`, so that `local-app` can use `FakeSqs`, `FakeS3` and `AwsTestRun` (`sqs-s3-plumbing`, design D9).
  - `AwsTestRun`: deletes the queues and the bucket that the client created with the prefix of the run, not only those it created itself (design D7).
  - `AwsErrors.EXPIRED_CREDENTIALS_CODES` and its test, if the gated check finds another code.
- `pom.xml`, `common/pom.xml`, `local-app/pom.xml`: the test JAR, and `maven-jar-plugin` pinned like the other plugins.
- `docs/`:
  - `docs/experiments/aws-environment-test.md`: the result of the gated check.
  - `docs/open-questions.md` and 0020's Consequences: after the gated check.
  - `docs/decisions/` (0005, 0009, 0020), `docs/decisions/README.md`, `docs/message-protocol.md`, `docs/roadmap.md` and `docs/open-questions.md` are already updated with the answers to Q1–Q6.
- Runtime: the AWS tests make calls to SQS and S3 with the credentials of the standard file and the region of the settings. No credentials in code, settings, commands or logs.
