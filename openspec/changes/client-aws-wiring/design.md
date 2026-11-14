# Design

## Context

- Why: proposal.md, "Why". What: the delta specs of `local-application` and `storage-layout`.
- What exists today:
  - `local-app`: `LocalApplication.run(args, settingsFile, err)` checks the arguments and the settings and returns 0; `HtmlOutput.build(BufferedReader, TextReader, Path)` builds the HTML and writes it through a temporary file (`local-app-local`). Its exceptions are listed in the `local-app-local` design, "Errors leaving `HtmlOutput.build`".
  - `common` (`sqs-s3-plumbing`): `AwsClients`, `QueueNames`, `Queues` (with the one receive method), `Received`, `Storage`, `AwsErrors`. They have no failure policy: an SDK exception reaches the caller.
  - The test code of `common`: `FakeSqs`, `FakeS3`, `AwsTestRun`, `AwsLeftoversCheck`, and `ExpiredCredentialsAwsTest`, which runs only with `AWS_PROFILE=expired-check`.
  - Checked on AWS in `sqs-s3-plumbing`: a receive from a deleted queue throws `QueueDoesNotExistException` (task 8.4), and a delete with the receipt handle of the last receive works 35 seconds after the receive (task 8.5). Not checked yet: the error code of expired credentials.
- The answers to Q1–Q6 of the proposal are recorded in 0005 ("The client ID"), 0009 ("No credentials at the client's startup"), 0020 ("A summary file that is not valid UTF-8", "`terminate` when the URL of the shared input queue is not known"), and in the proposal as P1 and P2. This design implements them and does not re-decide them.

## Goals / Non-Goals

**Goals:**
- Every step of the client's run, and every failure of 0020, can be tested locally on the fakes, with no AWS and no waiting (assignment p. 5).
- The client calls the SDK only through the shared code of `common`, so that every SDK pattern is the one already based on `code-examples/` and checked against AWS in `sqs-s3-plumbing`.
- The same code runs in the product and in the AWS tests; only the queue names and the bucket differ (`sqs-s3-plumbing`, P4).

**Non-Goals:**
- No EC2 call. The EC2 steps of `docs/architecture.md` (Startup 6–9, the safety net, Shutdown 8) are left for `ec2-deployment` and `scaling-and-lifecycle`; D2 marks where they go.
- No change to the HTML, the summary reader or the output file of `local-app-local`, except the summary file that is missing or not valid UTF-8 (0020).
- No change to `Storage`. `Queues` gets one method, `findQueueUrl` (D10), and `AwsClients` one check, `requireCredentials` (D11).

## Decisions

### D1. Classes

In `local-app`, package `dsp.ocr.localapp`:
- `ClientAws`: a record of what the run talks to: `Queues`, `Storage`, `QueueNames`, the bucket and the region. The product builds it from the settings with `QueueNames.SYSTEM` and `s3.bucket`; the AWS tests build it from an `AwsTestRun` (D7). It does not own or close the SDK clients.
- `TaskRun`: the run of one task (D2–D5). It takes the arguments, a `ClientAws`, the task ID, a `Sleeper` and the stream for messages, and returns the exit status. One instance per run, used by one thread.
- `S3TextReader implements TextReader`: reads a text with `Storage.readBytes` (D4).
- `Leftovers`: what the run has created in AWS and not yet deleted, in the order it was created. Every failure message lists it (D5).
- `StepFailure`: an unchecked exception that carries the name of the step that failed and the SDK exception as its cause.
- `Sleeper`: a functional interface with `sleep(Duration)`. The product uses `Thread::sleep`; the tests record the pause and do not wait.
- `LocalApplication.run(args, settingsFile, err)`: after the settings, creates the SQS and S3 clients with `AwsClients` and `CredentialsSource.CREDENTIALS_FILE` (0009), builds the `ClientAws`, generates the task ID, runs `TaskRun`, and closes the clients at the end. A package-private overload takes a function from the settings to a `ClientAws`, so that a local test gives it the fakes.

Why: `LocalApplication` stays the entry point that checks the input, and `TaskRun` holds the steps and the failure policy in one place that can be tested with fakes.

Options considered and rejected:
- All the steps in `LocalApplication.run`: the method would mix the argument checks, the creation of the clients and the whole policy of 0020, and a test could not give it fakes without the overload anyway.
- A class per step: many small classes for a sequence that is read top to bottom; one method per step inside `TaskRun` is easier to follow.

### D2. The order of the run

`TaskRun.run()`:
1. Logs the task ID and the input file's local name (0006, "The key of the input file": the client's log is the only place that has the name).
2. Startup:
   1. `createBucketIfMissing(bucket, region)` (0006).
   2. `createInputQueue(names)` (0001).
   3. `upload(S3Location(bucket, "tasks/<task ID>/input.txt"), inputFile)` (0006).
   4. `createResponseQueue(names, taskId)` (0001).
   5. Here `ec2-deployment` adds: checking for an available manager, counting instances, and launching a manager (architecture, Startup 6–9).
   6. `send(inputQueueUrl, NewTask(...))` (0005).
3. The waiting loop (D3).
4. The summary file and the HTML (D4).
5. Cleanup: `delete(responseQueueUrl, receiptHandle)` of the done message, then `deleteQueue(responseQueueUrl)`, then `deleteFolder(bucket, "tasks/<task ID>/")` (0007, 0001, 0006).
6. At the end, whatever happened in steps 2–5, unless the credentials expired: if `terminate` was given, `send(inputQueueUrl, Terminate(taskId))`: the client ID is the task ID (0005, "The client ID"; 0008, 0020). This is only the message; tagging the managers is added by the change that works with tags (proposal, "Decisions and open questions").

Each call of steps 2 and 5 is wrapped so that an SDK exception becomes a `StepFailure` with the step's name. Expired credentials are checked first, in every step (D5).

The input queue URL that `terminate` needs is known only after step 2.2. If the run failed before it, step 6 calls `queues.findQueueUrl(names.input())` (D10) and never creates the queue (0020, "`terminate` when the URL of the shared input queue is not known"):
- A URL: `terminate` is sent to it.
- Empty (the queue does not exist): `terminate` is not sent, and a warning is logged: `terminate was not sent: the shared input queue <name> does not exist`. The status stays 1. With `slf4j-simple` the log goes to the standard error stream, so the user sees it beside the error message.
- A failure of the lookup: a failure to send `terminate` (D5). Expired credentials: D5, nothing more is sent.

Before step 1, `LocalApplication` has already checked that there are credentials (D11), so a run with no credentials never reaches step 6.

Options considered and rejected:
- Sending `terminate` before the cleanup: 0020 says "at the end of its run", and the architecture puts it after the cleanup (Shutdown 7).
- Trying every cleanup step after one has failed: rejected in 0020.

### D3. The waiting loop

- Each round is one call of `queues.receive(responseQueueUrl, Done.class)`, which already does the long polling of 20 seconds, the receive count, and the log and delete of a message that fails to decode (0007, 0012).
- No message: the next round at once. The long polling already makes a round last 20 seconds.
- A `Done` with another task ID: logged at level error with the queue name, the SQS message ID, both task IDs and the body cut to 500 characters, then deleted, and the loop goes on (0012, "A done message of another task"). The body is re-encoded from the decoded message, since `Received` does not carry the raw body; a valid done message is short, so nothing is cut in practice.
- A `Done` with the run's task ID: the loop ends and returns the `Received`.
- A failure of the receive, or of the delete of another task's done message:
  - Expired credentials or a permanent access failure (`AwsErrors.isCredentialsOrAccessFailure`, 0020, "A permanent access failure"): the run ends as in D5.
  - A missing queue (`AwsErrors.isQueueMissing`): the run ends with the message that the response queue was deleted while the client waited, status 1, and `terminate` by D2 (0020). Verified on AWS: `QueueDoesNotExistException` (`sqs-s3-plumbing`, task 8.4).
  - Any other failure: logged at level warn, with the exception class, the AWS error code if there is one, and the message; then `sleeper.sleep(20 seconds)`, and the next round (0020). The code is logged so that an unknown code of expired credentials would be seen in the log (`sqs-s3-plumbing`, Risks).
- There is no end of the loop other than these (0008, 0020 Consequences).

Options considered and rejected: a loop of our own around `receiveMessage`: `Queues.receive` is the one receive method that 0012 requires of every consumer.

### D4. The summary file and the S3 text reader

- The summary file: `storage.readBytes(done.summaryFile())`.
  - Empty: a `SummaryException` with the message `summary file s3://<bucket>/<key> does not exist` (0020, "A summary file that does not exist"). The spec's MODIFIED requirement keeps the rule of 0018 for every other broken summary.
  - The bytes are decoded with a UTF-8 decoder whose malformed and unmappable actions are `REPORT`. A `CharacterCodingException` becomes a `SummaryException` with the message `summary file s3://<bucket>/<key> is not valid UTF-8` (0020, "A summary file that is not valid UTF-8").
  - The decoded string is given to `HtmlOutput.build` as a `BufferedReader` over a `StringReader`. So every message of a broken summary file comes out of the same exception, `SummaryException`.
  - Memory: the summary reader already keeps every line in memory (`local-app-local`, D3), and a line is about 200 bytes, so the bytes of the file add a second copy of the same small size: about 2 MB for 10,000 lines.
- `S3TextReader.read(location)`:
  - `storage.readBytes(location)`. Empty: an empty `Optional` (`text missing`).
  - The bytes are decoded with `StandardCharsets.UTF_8.newDecoder()` with `REPORT`, and `decode(ByteBuffer.wrap(bytes))`. A `CharacterCodingException` is already an `IOException` (`text unreadable`). A new decoder for each text, because a decoder keeps state.
  - A `RuntimeException` of the read: if `AwsErrors.isExpiredCredentials`, it is thrown unchanged; `HtmlReport` catches only `IOException`, so it leaves `HtmlOutput.build`, and `OutputFile` deletes the temporary file (`local-app-local` design, "Errors leaving `HtmlOutput.build`"). Any other `RuntimeException` is wrapped in an `IOException` whose message names the location (0018, 0020).
  - `readBytes`, not `open`: a text is small, and the whole object is needed before it can be decoded. The same holds for the summary file above.
- After `HtmlOutput.build` (by the exceptions of the `local-app-local` design):
  - `SummaryException`: the message of a broken summary file.
  - `IOException`: the message that the HTML could not be built, with the reason (a file could not be read or written).
  - A `RuntimeException` that is expired credentials: D5.
  - Any other `RuntimeException` (an SDK error while the summary file is read, or a bug): the message that the HTML could not be built, as for an `IOException`.
  - In all four, the done message, the response queue and the task folder stay, and the message lists them (0020, "When building the HTML fails").

Options considered and rejected:
- Downloading the summary file to a local file first: one more temporary file, and the reader already reads all of it before it writes.
- Reading the summary file as a stream (`storage.open`) through a strict `InputStreamReader`: the invalid bytes would surface as an `IOException` from inside `HtmlOutput.build`, which cannot be told apart from a failure to write the output, so it would need a reader of our own that turns that one exception into a `SummaryException`. Reading the bytes first is less code, at the cost of the memory above.
- `new String(bytes, UTF_8)`: replaces invalid bytes silently (0018).
- Catching only `SdkException` in the text reader: 0018 requires every failure of a text to be one line, and a bug in a single line's read should not lose the output.

### D5. The failure messages and the exit status

- Every failure ends the run with status 1 and one message to `err`, of the form `Error: <what failed>: <reason>.` followed by the list of `Leftovers`.
- `Leftovers` holds, in order: the response queue (with its name), the task folder `tasks/<task ID>/` in the bucket, and the done message. Each is added after the step that creates it succeeds, and removed after the step that deletes it succeeds. The bucket and the shared input queue are never listed: they are shared, and only the cleanup script deletes them (0001, 0006).
- Expired credentials, in any step (startup, the loop, the summary file, the texts, the cleanup, `terminate`): the message says that the credentials have expired, that a new session has to be started (AWS Details) and the client run again, and, if `terminate` was given, that it was not sent. The list of leftovers is printed too, so that the user knows what the cleanup script will find. No further call is made (0020).
- A permanent access failure (the codes of `AwsErrors.PERMANENT_ACCESS_CODES`, taken from the SQS and S3 documentation) is handled like expired credentials in every step; only the first lines of the message differ: that AWS refused the credentials or the permissions, with the exception class, the code and the message, and that a retry would not change it (0020). Added after the review of the waiting loop, where `AccessDenied` would have waited for ever.
- A failure of `terminate`: one more line, `terminate was not sent: <reason>`, after the earlier message if there was one. Status 1.
- After the output file was written and a cleanup step failed, the message says that the output file was written, and the file stays (0020).
- A run with no failure prints nothing to `err` and returns 0. The log has the progress (task ID, sent, done received, output written).
- No key, secret or token is ever printed: the messages hold the step, the exception class, the AWS error code and the SDK's message, which does not contain credentials.

Options considered and rejected:
- A different exit status per failure: rejected in 0020 ("Two messages and one status").
- Not listing leftovers after expired credentials: 0020 does not require it, but the same list in every failure is one rule, and it costs nothing.

### D6. Local tests on the fakes

- `common` produces its test JAR (`maven-jar-plugin`, goal `test-jar`), and `local-app` depends on it with `<type>test-jar</type>` and scope `test` (`sqs-s3-plumbing`, design D9). `maven-jar-plugin` is pinned in the root POM like the other plugins; its version is checked at the first build. It is the plugin that Maven already uses to package every module, so no new plugin is added (0011).
- The classes that `local-app` uses from the test code of `common` (`FakeSqs`, `FakeS3`, `AwsTestRun`) and the members it calls become public where they are package-private.
- `TaskRunTest` drives `TaskRun` with a `ClientAws` on `FakeSqs` and `FakeS3`:
  - The done message is put in the response queue before the loop starts, by a hook of the test that runs after the new task is sent (the fakes have no long polling, so an empty queue would make the loop turn without a pause).
  - Failures are made with `failNext(method, exception)`, with real SDK exceptions: an `SqsException` or `S3Exception` built with the error code `ExpiredToken`, a `QueueDoesNotExistException`, and an `SdkClientException` for a network failure.
  - The `Sleeper` records each pause and does not wait.
- `S3TextReaderTest`: a text, a missing key, the byte `0xFF`, an `S3Exception` (not an `IOException`) that gives `text unreadable` while the other lines are written, and expired credentials that stop the build and leave no temporary file. This is the test that `local-app-local` asked for (roadmap, item 5).
- `LocalApplicationTest`: the existing tests stay. `validInputReturnsZero` now runs a whole task on the fakes through the overload of D1.

### D7. AWS tests

- `ClientAwsTest`, in the test code of `local-app`, with the tag `aws`, run by `mvnw -Paws-tests verify` like the tests of `common` (`sqs-s3-plumbing`, P3). The profile `aws-tests` already applies to every module.
- Each test:
  - Creates an `AwsTestRun`. The `ClientAws` is built from it: its `Queues`, its `Storage`, its `QueueNames` (`dsp-ocr-test-<run ID>`), its bucket and its region. The client never sees `dsp-ocr-input` or `s3.bucket` (proposal, P1).
  - Gives `TaskRun` a task ID that the test generates, so that it knows the names of the response queue and the task folder in advance.
  - Starts a thread that plays the manager:
    1. Receives from the run's input queue with `queues.receive(url, NewTask.class, Terminate.class)` until it gets the new task.
    2. Checks the input file in S3 against the local file, byte for byte.
    3. Writes the texts and the summary file under `tasks/<task ID>/` with keys of its own (0006 leaves the real keys to `manager-core` and `worker-loop`; the client takes them from the done message and the summary file). One text is in Hebrew.
    4. Sends the done message to the response queue URL in the new task, and deletes the new task message.
  - Runs `TaskRun` in the test's thread, inside `assertTimeoutPreemptively` of 3 minutes, so that a broken manager thread cannot leave the client waiting forever.
  - Checks the result, and the state of SQS and S3, then closes the run.
- `AwsTestRun` changes, so that what the client creates is also deleted when a test fails:
  - `expectBucket()`: records the run's bucket for the cleanup without creating it, so that the client's own `createBucketIfMissing` is what creates it.
  - `close()` also lists the queues whose name starts with the run's prefix (`listQueues` with `queueNamePrefix`), and deletes those it did not create itself, so that the response queue that the client created is deleted too. Its local test is extended.
- The cases (proposal, P1):
  1. A successful run with `terminate`: the manager thread checks the input file and the fields of the new task; the test checks the output file (with the text in Hebrew), that the done message, the response queue and every object of `tasks/<task ID>/` are gone, and that the run's input queue holds a `terminate` message whose client ID is the task ID.
  2. A broken summary file (invalid JSON on line 2), with `terminate`: status 1, the message of a broken summary file that names line 2, and the response queue, the task folder and the done message are still there (the done message is received again after its visibility timeout), and a `terminate` message is in the input queue. Then the run's cleanup deletes them.
- `QueuesAwsTest` gets one case for `findQueueUrl` (D10): the URL of an existing queue is the one that `createQueue` returned, and a name with no queue gives an empty result (proposal, P1).
- After the run, `mvnw -Paws-leftovers verify` checks that nothing with `dsp-ocr-test-` is left.

Options considered and rejected:
- Running the client against the system's real queue and bucket: proposal, P1.
- The thread that plays the manager in a separate process (a small `main`): more setup for the same calls.
- Recording the response queue from the new task message that the manager thread receives: a client that fails before it sends the new task would leave its queue unrecorded.

### D8. The gated check of expired credentials

- The procedure of `sqs-s3-plumbing`, design D11, unchanged: the student copied `[default]` to `[expired-check]` in the credentials file before the session ended; this was done, and the credentials are expected to expire at about 13:00 (2026-11-14).
- The task runs only after the student says that the credentials have expired. `ExpiredCredentialsAwsTest` is also enabled only with `AWS_PROFILE=expired-check`, so `mvnw -Paws-tests verify` without it skips the test.
- Beside `ExpiredCredentialsAwsTest`, the same run has `ClientExpiredCredentialsAwsTest` in `local-app` (proposal, P2): tagged `aws`, and enabled only with `AWS_PROFILE=expired-check`. It runs `TaskRun` with the `ClientAws` of an `AwsTestRun` and with `terminate`, and checks:
  - status 1, and the message of expired credentials, which says that `terminate` was not sent;
  - the step that failed is the first one, creating the bucket, and the message lists nothing as left.
  - Nothing can be listed in AWS with expired credentials, so that nothing was created is checked by the message here, and in AWS by the leftovers check of task 12.2, with valid credentials.
- `mvnw -Paws-tests verify` with `AWS_PROFILE=expired-check` would run every AWS test with expired credentials, so the two tests are named on the command line with `-Dtest`, and the other tests do not run.
- If a printed code is not `ExpiredToken`, `AwsErrors.EXPIRED_CREDENTIALS_CODES` and its tests are updated, and the client's tests of D6 use the real code.

### D9. `code-examples/` and this design

- The client makes no SDK call of its own: every call goes through `Queues`, `Storage` and `AwsClients`, which follow `code-examples/` and record where they differ from it (`sqs-s3-plumbing`, design D8).
- One more difference that matters to the client: `SendReceiveMessages.java` receives once and deletes at once. Here the done message is deleted only after the HTML is built (0007).
- Two new SDK calls, both in the shared code and not in the client: `getQueueUrl` (D10) and `resolveCredentials()` on the provider (D11). `getQueueUrl` follows `SendReceiveMessages.java`, which calls it after it creates a queue (one call too many there, `sqs-s3-plumbing`, design D4); here it is used alone, where the queue must not be created. `resolveCredentials()` is not in `code-examples/`, which set no credentials at all.

### D10. Looking up a queue URL by name (0020)

- `Queues.findQueueUrl(String queueName)`: `getQueueUrl` with the name. It returns the URL, or an empty `Optional` when SQS throws `QueueDoesNotExistException`. Every other exception reaches the caller.
- `FakeSqs` implements `getQueueUrl`, and throws `QueueDoesNotExistException` for a name it does not have.
- Checked on AWS in `QueuesAwsTest` (D7): that a missing queue gives `QueueDoesNotExistException` on `getQueueUrl` too, as it does on a receive (`sqs-s3-plumbing`, task 8.4).
- Options considered and rejected: returning the exception to the caller and letting it use `AwsErrors.isQueueMissing`: every caller would repeat the same catch, for a lookup whose "not found" is a normal answer.

### D11. Checking the credentials before the first call (0009)

- `AwsClients.requireCredentials(CredentialsSource.CREDENTIALS_FILE)` builds the same provider as the clients (`ProfileCredentialsProvider.create()`) and calls `resolveCredentials()` once. It reads the local credentials file only; it makes no call to AWS.
- If the provider has no credentials, the SDK throws an `SdkClientException`. The check turns it into a `MissingCredentialsException` (in `common`) whose message says that no credentials were found in the credentials file for the profile `<name>`, and that they are copied from AWS Details. The profile name is read the way the SDK reads it (`AWS_PROFILE`, or `default`); the exact SDK method is checked at the first build.
- `LocalApplication.run` calls it after the settings and before it creates the clients. On the exception it prints the message and returns 1: no `TaskRun`, no call, no `terminate` (0009, "No credentials at the client's startup").
- Tests: a package-private overload takes the provider, so that a local test gives a `ProfileCredentialsProvider` built on a credentials file in a temporary folder (missing, or without the profile). The real credentials file is never read in a test.
- The message never contains a key: when the check passes, the credentials it resolved are dropped at once and never printed.
- Options considered and rejected: making the check inside `TaskRun`: it is about the clients, not the task, and `TaskRun` would have to know which source the clients use.

### Failure cases

- The client dies (killed, the computer stops): it is not resumed (0020). What it created stays: the response queue, the task folder, and maybe the new task message, which a manager still processes; its done message is never read. The cleanup script deletes them (0008).
- The client stalls in a call: the SDK's socket timeout ends the call, and `standard` retries it (`sqs-s3-plumbing`, design, Failure cases); then the policy of D3 or D5 applies.
- The communication breaks:
  - In the waiting loop: one log line every round, every 20 seconds, until the network returns (0020).
  - In any other step: the step fails after three attempts, the run stops with status 1, and `terminate` is still tried.
  - While a text is read: that line is `text unreadable`.
- The manager dies after it received the task: the task returns to the shared input queue (0008); the client keeps waiting and does not know (0008: the client does not track a manager).
- A done message that the client cannot use (it fails to decode, or is of another task): logged and deleted, and the client waits on (0012).
- The response queue is deleted by someone else: D3.
- The credentials expire: D5.
- The HTML takes longer than the visibility timeout of the response queue (30 seconds): the done message becomes visible again, but the client no longer receives, and its receipt handle still deletes it (task 8.5 of `sqs-s3-plumbing`).

### Scalability and threads

- The client has one thread. It has nothing to do in parallel: it waits for one done message, and the HTML is built one text at a time (`local-app-local`).
- The AWS tests have a second thread, which plays the manager; it shares the run's SDK clients, which are thread-safe.
- Many clients in parallel do not share anything that they write: each has its own response queue, task folder and task ID (0001, 0005). They share the bucket and the shared input queue, which each one creates if it is missing; the assignment lets us assume there is no race between clients creating them (assignment p. 8, 0001).
- Memory: one summary file in memory as a list of short lines, and one text at a time.
- The cost per client: a constant number of calls for the setup and the cleanup, a receive every 20 seconds while it waits, and one read per line of the input file.

## Risks / Trade-offs

- [The error code of expired credentials is not the expected one] → the gated check (D8) finds it. Until then, an unknown code is treated as any other failure: in the waiting loop it is logged with its code every 20 seconds, and in any other step the client stops with status 1 and tries `terminate`, which fails too.
- [The waiting loop has no end] → by design (0008, 0020). The user stops the client, and the cleanup script deletes what is left.
- [A test of the client against AWS waits forever if the manager thread fails] → `assertTimeoutPreemptively`, and the run's cleanup in `close()`.
- [The client's response queue is left after a failed AWS test] → `AwsTestRun.close()` deletes every queue with the run's prefix (D7), and the leftovers check finds what a killed run left.
- [The test JAR of `common` puts test classes on the test classpath of `local-app`] → scope `test`, so they never reach `local-app.jar`. The build-and-packaging requirement "The JARs carry no credentials" is unaffected.

## Migration Plan

- Nothing is deployed yet. To roll back: restore `LocalApplication.run` to return after the settings, remove the new classes and tests, and remove the test JAR from the POMs.
- Before the AWS tests, `config/app.properties` must hold the real region. The client's AWS tests do not use `s3.bucket` (D7).
