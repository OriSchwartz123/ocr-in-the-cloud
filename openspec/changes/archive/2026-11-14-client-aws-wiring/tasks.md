# Tasks

Every task is first verified locally, with `mvnw.cmd clean verify`, which needs no AWS account, no credentials and no internet (assignment p. 5). A task marked **[AWS]** runs only afterwards, with `mvnw.cmd -Paws-tests verify`, with the student's approval, using the credentials of the standard credentials file and the region from `config/app.properties`. Never write a key in a command, a file or a log. No task calls EC2.

## 1. Remaining decisions

- [x] 1.1 Record the student's answers to Q1–Q6 of proposal.md: Q1 in 0005 ("The client ID"), Q2 in 0009 ("No credentials at the client's startup"), Q3 and Q6 in 0020 ("A summary file that is not valid UTF-8", "`terminate` when the URL of the shared input queue is not known"), each under its own subheading in every section, with the reasons and the rejected options; update `docs/decisions/README.md` and `docs/message-protocol.md` (the client ID). Record Q4 and Q5 as P1 and P2 in proposal.md. State in proposal.md that only the `terminate` message is implemented, check that the tags of `terminate` are in `docs/roadmap.md`, and record in `docs/open-questions.md` that 0020 and the roadmap name different changes for them. Verify: no Q section is left in proposal.md. Done before apply, at the student's request.
- [x] 1.2 Bring the delta specs, design.md and this file into line with the answers. Verify: `openspec validate client-aws-wiring --strict` passes, and design.md has no point left open for a question. Done before apply, at the student's request.

## 2. Build and test setup

- [x] 2.1 Make `common` produce its test JAR (`maven-jar-plugin`, goal `test-jar`), pin `maven-jar-plugin` in the root POM's `pluginManagement`, and add the test JAR to `local-app` with scope `test` (design D6). Make `FakeSqs`, `FakeS3`, `AwsTestRun` and the members that `local-app` calls public where they are not. Verify: a local test in `local-app` that creates a `FakeSqs` compiles and passes; `mvnw.cmd clean verify` passes; `local-app.jar` contains no class of the test code of `common` (`jar tf`).

## 3. Shared code: the queue URL and the credentials check

- [x] 3.1 Add `Queues.findQueueUrl`, and `getQueueUrl` to `FakeSqs` (design D10, 0020). Verify with local tests on `FakeSqs`: an existing queue gives the URL that its creation returned; a name with no queue gives an empty result and creates nothing; another exception set with `failNext` reaches the caller.
- [x] 3.2 **[AWS]** Add the case of design D7 to `QueuesAwsTest`: `findQueueUrl` of a queue of the run gives the URL that `createQueue` returned, and of a name with the run's prefix and no queue gives an empty result. Verify: it passes, and the leftovers check finds nothing (task 12.2). If SQS throws something other than `QueueDoesNotExistException`, stop and report it with options.
- [x] 3.3 Add `AwsClients.requireCredentials` and `MissingCredentialsException` (design D11, 0009). Check at the build which SDK method gives the profile name the way the provider reads it. Verify with local tests, on a provider built on a credentials file in a temporary folder: a file that does not exist, and a file without the profile, each give the exception with the profile's name in its message; a file with the profile passes; no test reads the real credentials file, and no message contains a key.

## 4. The S3 text reader

- [x] 4.1 Add `S3TextReader` (design D4, 0018, 0020). Verify with local tests on `FakeS3`:
  - A text in Hebrew and `€` is returned unchanged.
  - A missing key gives an empty result.
  - The byte `0xFF` gives an `IOException`, and the result never contains `�`.
  - An `S3Exception` from the fake (not an `IOException`) gives an `IOException` that names the location.
  - An `S3Exception` with the code `ExpiredToken` is thrown unchanged.
- [x] 4.2 Verify `S3TextReader` inside `HtmlOutput.build`, with a summary file of three successful lines (design D6):
  - An SDK exception on line 2 gives `<p>LINK text unreadable</p>` for line 2, and lines 1 and 3 are written.
  - Expired credentials on line 2 leave `HtmlOutput.build` as that exception, write no output file, leave an existing output file unchanged, and leave no `ocr-*.tmp`.

## 5. The run of a task: startup

- [x] 5.1 Add `ClientAws`, `Sleeper`, `StepFailure`, `Leftovers` and `TaskRun` with the startup steps (design D1, D2): the log of the task ID and the local file name; creating the bucket and the shared input queue; uploading the input file to `tasks/<task ID>/input.txt`; creating the response queue; sending the new task. Verify with local tests on the fakes:
  - With nothing in the fakes, the bucket and `dsp-ocr-input` (visibility timeout 60) exist afterwards; with both already there, their objects and messages are unchanged.
  - The object `tasks/<task ID>/input.txt` holds exactly the bytes of an input file named `my images.txt`, and no key contains `my images`.
  - The calls come in the order: bucket, input queue, upload, response queue, send.
  - The new task message has the task ID, the location of the input file, the URL of `dsp-ocr-response-<task ID>`, worker-files-n and manager-clients-n of the arguments.
  - Two runs get different task IDs.
- [x] 5.2 A failed startup step (design D2, D5). Verify with local tests, failing each step in turn with `failNext` and an `SdkClientException`:
  - The steps after it are not done.
  - The exit status is 1, and the message names the step and lists exactly what was created before it (nothing after the bucket; the task folder after the upload; the response queue too after its creation).

## 6. The waiting loop

- [x] 6.1 Add the waiting loop (design D3, 0007, 0012, 0020). Verify with local tests on `FakeSqs`, with a `Sleeper` that records:
  - Its own done message ends the loop, and the message is still in the queue at that point.
  - A done message of another task, before its own, is logged with the queue name, the SQS message ID and both task IDs, deleted, and the loop goes on to its own.
  - A body `hello` is logged and deleted by the receive method, and the loop goes on.
  - One receive that fails with an `SdkClientException` is logged with its class, and the next receive comes after one recorded pause of 20 seconds.
  - Empty rounds cause no pause.
  - A `QueueDoesNotExistException` stops the loop with the message that the response queue was deleted while the client waited, no further receive, and status 1.

## 7. The summary file, the HTML and the cleanup

- [x] 7.1 Read the summary file from the location in the done message with `readBytes` and strict UTF-8 decoding, and call `HtmlOutput.build` with `S3TextReader` (design D4). Verify with local tests on the fakes:
  - A summary file at the key `tasks/<task ID>/any-name` with two successful lines and one failed line gives the HTML of those three lines.
  - A summary file that does not exist gives the message of a broken summary file that names the bucket and the key and says that it does not exist, and no output file.
  - The byte `0xFF` on the second line of the summary file gives the message of a broken summary file that names the bucket and the key and says that it is not valid UTF-8, with no line, and no output file (0020).
- [x] 7.2 A failed HTML build (design D4, D5, 0020). Verify with local tests:
  - A summary file with invalid JSON on line 2: the message of a broken summary file that names line 2; the done message, the response queue and the task folder are still in the fakes and are listed in the message; status 1; no output file.
  - An output folder deleted after the arguments were checked: a different message, that the HTML could not be written; the same leftovers; status 1.
- [x] 7.3 The cleanup after a successful build (design D2, 0007). Verify with local tests:
  - After a run, the done message, the response queue and every object of `tasks/<task ID>/` are gone, an object of another task folder is kept, and the status is 0 with nothing printed to `err`.
  - The deletes come in the order: done message, response queue, task folder.
  - Deleting the response queue fails: the task folder is not deleted, the message lists the response queue and the task folder and says that the output file was written, the output file stays, and the status is 1.

## 8. terminate and expired credentials

- [x] 8.1 The `terminate` message at the end (design D2, 0005, 0008, 0020). Verify with local tests:
  - A successful run with `terminate`: a `terminate` message whose client ID is the task ID is in the shared input queue, sent after the task folder was deleted.
  - Without `terminate`: no `terminate` message, after a success and after a failure.
  - With `terminate`, after a failed startup step, a failed round that stopped the loop (deleted response queue), a failed HTML build and a failed cleanup step: the message is still sent, and the status is 1.
  - With `terminate`, creating the bucket fails and the shared input queue exists: `getQueueUrl` is called, `createQueue` is not, and `terminate` is sent to it.
  - With `terminate`, creating the bucket fails and there is no shared input queue: no queue is created, no `terminate` is sent, the log says that `terminate` was not sent because the shared input queue does not exist, and the status is 1.
  - Sending `terminate` fails: the message says that `terminate` was not sent, after the earlier message if there was one, and the status is 1.
- [x] 8.2 Expired credentials in every step (design D5, 0020). Verify with local tests, with an `SqsException` or `S3Exception` with the code `ExpiredToken`, in: creating the bucket, the upload, a receive of the loop, reading the summary file, reading a text, a delete of the cleanup, and the lookup of the input queue's URL:
  - The message says that the credentials have expired and that a new session has to be started and the client run again; with `terminate` given, it says that `terminate` was not sent.
  - No call is made after the failed one, `terminate` is not sent, there is no pause, and the status is 1.
  - The message lists what was left.

## 9. The entry point

- [x] 9.1 Connect `LocalApplication.run`: after the settings, check the credentials (design D11), create the clients with `AwsClients` and `CREDENTIALS_FILE`, build `ClientAws` with `QueueNames.SYSTEM` and `s3.bucket`, run `TaskRun`, and close the clients (design D1). Verify:
  - The existing tests of `LocalApplicationTest` pass; argument and settings errors still make no call to AWS (the overload is given a factory that fails the test if it is called).
  - With no credentials for the profile, with `terminate` given: the message of 0009 with the profile's name, status 1, and the factory of the clients is never called.
  - `validInputReturnsZero` runs a whole task on the fakes through the overload and returns 0.
  - `mvnw.cmd clean verify` passes with no credentials file and no network.
- [x] 9.2 Update `docs/architecture.md` where this change made a point concrete (the input file's key, the credentials check at startup, the order of the cleanup, `terminate` at the end whatever failed and never creating the input queue for it, the messages of 0020) and mark the EC2 steps as not yet built. Verify: the terms are those of `docs/glossary.md`, and every point cites its decision.

## 10. AWS tests of the client

- [x] 10.1 Extend `AwsTestRun` (design D7): `expectBucket()`, and `close()` deletes every queue with the run's prefix that it did not create. Verify with its local test on the fakes: a queue created by other code with the run's prefix, and a bucket that `expectBucket()` recorded and other code created, are both gone after `close()`, also when the test failed; a queue with another prefix is kept.
- [x] 10.2 **[AWS]** Add `ClientAwsTest` to `local-app`, with the tag `aws`, the thread that plays the manager and `assertTimeoutPreemptively` of 3 minutes, with the two cases of design D7 (proposal, P1). Verify: it passes; its log shows the run ID and no credentials; the client used only names with the run's prefix.

## 11. The gated check of expired credentials

- [x] 11.1 Add `ClientExpiredCredentialsAwsTest` to `local-app` (design D8, proposal P2): tagged `aws`, enabled only with `AWS_PROFILE=expired-check`. Verify locally: `mvnw.cmd clean verify` does not run it, and `mvnw.cmd -Paws-tests verify` without `AWS_PROFILE` reports it as skipped.
- [x] 11.2 **[AWS] Moved to `docs/open-questions.md` ("Verify in the lab", 2026-11-14): the credentials of `expired-check` were still valid, and the profile stays in the file until it is run.** Run only after the student says that the credentials of the profile `expired-check` have expired** (expected at about 13:00 on 2026-11-14). Until then, skip this task and go on with the others. Moved from `sqs-s3-plumbing`, task 8.3; the procedure of its design D11:
  - Run only `ExpiredCredentialsAwsTest` and `ClientExpiredCredentialsAwsTest`, with `AWS_PROFILE=expired-check` set in the shell (the name of a profile, not a key) and the two tests named with `-Dtest` (design D8). Read the output before recording it.
  - Record in `docs/experiments/aws-environment-test.md`: the exception class, the error code and the HTTP status of SQS and of S3; whether the credentials stopped working when the session ended or only later; and what the client printed and returned.
  - If a code is not `ExpiredToken`, update `AwsErrors.EXPIRED_CREDENTIALS_CODES`, its tests (`sqs-s3-plumbing`, task 3.3) and the codes of the local tests of task 8.2, and run `ClientExpiredCredentialsAwsTest` again.
  - Remove the item from `docs/open-questions.md`, and update 0020's Consequences, which say that the code has to be verified.
  - Ask the student to delete the profile `expired-check` from the credentials file. The file is outside the repository and is not edited by the assistant.

  Verify: the experiment file has the codes and the client's result, the client test passed, the open question is gone, and `mvnw.cmd clean verify` passes.

## 12. Integration checks

- [x] 12.1 Run `mvnw.cmd clean verify` with no credentials file and no network. Verify: the build succeeds, and no AWS test runs.
- [x] 12.2 **[AWS]** Run `mvnw.cmd -Paws-tests verify` once from the start (the tests of `common` and of `local-app`), and then `mvnw.cmd -Paws-leftovers verify`. Verify: both pass, and the check finds no queue, no bucket and no object with the prefix `dsp-ocr-test-`. If it fails, delete what it lists by hand, and find which test did not clean up.
- [x] 12.3 Scan the repository for credentials before the commit (CLAUDE.md): access key IDs (`AKIA`, `ASIA`), secret keys, session tokens, and `aws_access_key_id`, `aws_secret_access_key` and `aws_session_token` outside `.gitignore`. Verify: nothing is found. If anything is found, stop.

## Workflow follow-up

- Summarize what was implemented and why, in terms the student can explain in the exam, with references to the decisions (CLAUDE.md).
- Archive the change after review, and sync the specs.
- Then propose `worker-loop` (`docs/roadmap.md`, item 6).
