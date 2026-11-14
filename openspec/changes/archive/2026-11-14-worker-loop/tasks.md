# Tasks

Every task is first verified locally, with `mvnw.cmd clean verify`, which needs no AWS account, no credentials and no internet (assignment p. 5). A task marked **[AWS]** runs only afterwards, with `mvnw.cmd -Paws-tests verify`, with the student's approval, using the credentials of the standard credentials file and the region from `config/app.properties`. Apply stops before the first **[AWS]** task and waits for that approval. If an AWS test fails, stop and show the error; do not fix it alone. Never write a key in a command, a file or a log. No task calls EC2.

## 1. Remaining decisions

- [x] 1.1 Record the student's answers to Q1–Q12 of proposal.md: Q1 in 0011 ("The worker's queue URL arguments"), Q2 in 0001 ("Creating the worker queue before the manager exists"), Q3 in 0009 ("No credentials at the worker's startup"), Q4–Q9 in the new decision 0021, Q10 in 0006 ("The key of a text object"), each under its own subheading in every section, with the reasons and the rejected options; Q11 and Q12 as P1 and P2 in proposal.md. Read the SQS reference for the codes of a receipt handle (0021). Move the measurement to `ec2-deployment` in 0013, `docs/roadmap.md` (item 9, as a task of its own) and `docs/open-questions.md`. Update `docs/decisions/README.md`, `docs/architecture.md` and `docs/message-protocol.md`. Remove the closed items from `docs/open-questions.md`, and add the two that this change opens. Verify: no Q section is left in proposal.md. Done before apply, at the student's request.
- [x] 1.2 Bring the delta specs, design.md and this file into line with the answers. Verify: `openspec validate worker-loop --strict` passes, and no artifact refers to a Q as open. Done before apply, at the student's request.

## 2. Build and test setup

- [x] 2.1 Add the test JAR of `common` to `worker` with scope `test` (design D8). Verify: a local test in `worker` that creates a `FakeSqs` compiles and passes; `mvnw.cmd clean verify` passes; `worker.jar` contains no class of the test code of `common` (`jar tf`).

## 3. Shared code in `common`

- [x] 3.1 Add `Storage.uploadText` (design D7, 0006). Verify with local tests on `FakeS3`: a text in Hebrew and `€` is stored as exactly its UTF-8 bytes with the content type `text/plain; charset=utf-8`; an empty text gives an empty object; a second upload to the same key replaces the first.
- [x] 3.2 Add `Queues.createWorkerQueue` and `Queues.createQueue` (design D7, 0001). Verify with local tests on `FakeSqs`: the worker queue has the attribute of 60 seconds; the other has no visibility attribute; creating either twice returns the same URL.
- [x] 3.3 **[AWS]** Add to `QueuesAwsTest`: a worker queue of the run has a visibility timeout of 60 seconds, and a queue from `createQueue` has 30 seconds. Verify: it passes, and the leftovers check finds nothing (task 9.3).
- [x] 3.4 Extend `AwsClients.requireCredentials` to the instance profile (design D7, 0009). Verify with a local test, on a provider that throws an `SdkClientException`: the exception is `MissingCredentialsException`, and its message names `LabInstanceProfile` and has no key. No test calls the real metadata service.
- [x] 3.5 Add `AwsErrors.isReceiptHandleError` with `ReceiptHandleIsInvalid` and `MessageNotInflight` (design D7, 0021). Verify with local tests: each code is recognized, also as the cause of another exception; `ExpiredToken`, `AccessDenied` and `QueueDoesNotExist` are not; and neither code is recognized by `isQueueMissing` or `isCredentialsOrAccessFailure`.
- [x] 3.6 Add `AwsErrors.isReceiptHandleCallError`, which also recognizes `InvalidParameterValue`, for an extension, a release and a delete only (0021, "The code of an invalid receipt handle on AWS"; added after the AWS test of 9.1 found the code). Verify with local tests: `InvalidParameterValue` is recognized by it and not by `isReceiptHandleError`, `isQueueMissing` or `isCredentialsOrAccessFailure`.

## 4. The worker's arguments and startup

- [x] 4.1 Add `credentials`, `queue.worker` and `queue.results` to `WorkerArguments` (design D1, 0009, 0011). Verify with local tests: no `credentials` gives the instance profile; `profile` gives the file; `env` and a second `credentials` fail and name `credentials`; a missing `queue.results` fails and names it; a queue URL with `_` in the queue name is accepted; a queue URL with a space fails; the settings file still rejects `queue.worker` as an unknown key; the existing tests of `ocr.tessdata` still pass.
- [x] 4.2 The startup order of design D2 in `Worker.run`. Verify with local tests: a settings error makes no credentials check; a missing `eng.traineddata` makes no credentials check; a failed credentials check initializes no engine and makes no call to SQS or S3, and prints the source; the exit status is 1 in each case.

## 5. Handling one image task

- [x] 5.1 Add `ImageTaskHandler` (design D3). Verify with local tests on `FakeSqs` and `FakeS3`, the `TestServer` and a fake recognizer:
  - Success with `HELLO` on line 7: the object `tasks/<task ID>/texts/7.txt` holds `HELLO`; the result has success true, that location, the task ID, line 7 and the link; the calls come in the order upload, send, delete.
  - 404: a result with `HTTP 404`, then a delete, and no object in S3.
  - 503: no result, no delete, one release (visibility 0), and a log line with the link and `HTTP 503`.
  - Receive count 4: no request to the `TestServer`, a result with `failed after 3 attempts`, then a delete. Receive count 3: processed.
- [x] 5.2 The failures of a call inside the handler (design D6, 0021). Verify with `failNext`, with an `SdkClientException`:
  - The upload fails: no send, one release, no exception out of the handler.
  - The send fails: one release, no delete.
  - The delete fails: logged, no release, no exception out.
  - The release fails: logged, no exception out.
  - A `ReceiptHandleIsInvalid` or `InvalidParameterValue` error on the delete or the release: logged, and not a stop of the worker (0021, "The code of an invalid receipt handle on AWS").
  - A `QueueDoesNotExistException` on the send, and an `ExpiredToken` error on the upload, each reach the caller as a stop of the worker (design D6), with no release.

## 6. The Extender

- [x] 6.1 Add `Extender` (design D5, 0007, 0021), with its times as parameters. Verify with local tests on `FakeSqs`, in milliseconds:
  - A registered message gets one visibility request of the timeout value per interval.
  - After `remove`, no request for that message is made, also when `remove` is called during a round.
  - Two registered messages are both extended by the one thread; a network error on the first does not keep the second from being extended in the same round, and the first is extended again in the next round.
  - A message registered for longer than the limit is no longer extended, and an error naming its link, task ID and line is logged.
  - A round that throws an unexpected `RuntimeException` (for example from a fake that throws one on `changeMessageVisibility`): the exception is logged, and the next round extends every registered message again.
  - An extension that fails with `ReceiptHandleIsInvalid`, one that fails with `MessageNotInflight`, and one that fails with `InvalidParameterValue`: each is logged as a race with the line of the message, the entry is removed, `WorkerStop` is not signalled, and the other registered message is still extended.
  - Threads that register and remove messages while rounds run: no exception, and no extension after a removal.
- [x] 6.2 Connect the Extender to `ImageTaskHandler`. Verify: a recognizer that takes three intervals gives extension requests during the processing, and none after the delete or the release.

## 7. Threads and the loop

- [x] 7.1 Add `ProcessingLoop`, `WorkerStop` and the threads in `Worker.run` (design D4, D6, 0021). Verify with local tests on the fakes:
  - Two threads: an image task whose server waits before it answers, and a readable one; the result of the second is sent before the first download ends.
  - A failed receive (`SdkClientException`) is logged, and the next receive of that thread comes after one recorded pause of 20 seconds; an empty receive causes no pause.
  - A `QueueDoesNotExistException` on a receive: the worker logs that its manager's queues are gone, makes no further call to SQS or S3, and `Worker.run` returns 1.
  - An `ExpiredToken` error on a receive: the log says that the credentials have expired, and `Worker.run` returns 1.
  - An extension that fails with `ReceiptHandleIsInvalid` while the worker runs: the worker goes on, and processes its next message.
  - A `RuntimeException` thrown by a fake recognizer: it is an unknown exception, so `ImageProcessor` logs it with its stack trace (P3); the message is released, and the thread goes on to the next message. A recognized error (a permanent error, an `IOException`, a status, out of memory) is logged without a stack trace (a test in `ImageProcessorTest`).
  - A bug out of the handler itself is logged with its stack trace, and the message is released (`ImageTaskHandlerTest`).
  - No log line contains a key.

## 8. Tests left from `worker-ocr-local` (P2)

- [x] 8.1 Add a test for each condition of the requirement "Conditions of the worker's own environment are transient errors". Verify: each gives a transient error; the interrupted download leaves the thread marked as interrupted; the tests need no internet.

## 9. AWS tests

- [x] 9.1 **[AWS]** Add `WorkerLoopAwsTest` (design D9). Verify: each case passes:
  - A readable image (with the real engine; skipped without `eng.traineddata`): the text object, the result and an empty worker queue.
  - A 404: an error result, and the message is gone.
  - A 503 every time: exactly `failed after 3 attempts` after the third release, by the real receive count.
  - A recognizer that takes 70 seconds: no second receive of its message during it, and one result.
  - An extension after the message was deleted, and an extension with the receipt handle of an earlier receive: record both codes in `docs/experiments/aws-environment-test.md`, and check that `isReceiptHandleError` recognizes them. If one is not recognized, stop and report it with options. Then remove the item from `docs/open-questions.md`.
  - The worker queue deleted while the worker runs: the worker exits with status 1.
- [x] 9.2 **[AWS]** Run the worker JAR by hand once against the queues and bucket of a test run, with `credentials=profile`, and check the log. Verify: one image task gives one result; Ctrl+C ends the process; the message of an image in hand returns to the queue within 60 seconds. Delete the run's resources afterwards.
- [x] 9.3 **[AWS]** Run the leftovers check (`-Paws-leftovers`). Verify: it finds no queue, bucket or object with the prefix `dsp-ocr-test-`.

## 10. Documents

- [x] 10.1 Update `docs/roadmap.md` item 6 with anything that changed during apply. Verify: every item of `docs/open-questions.md` that this change closes is gone, and nothing it opened is missing there.
