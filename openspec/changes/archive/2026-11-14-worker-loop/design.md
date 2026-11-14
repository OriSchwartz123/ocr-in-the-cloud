# Design

## Context

- `worker` has everything that processes one image: `ImageProcessor.process(link)` returns exactly one `ImageOutcome` (success, permanent error, transient error) and never throws; `ImageDownloader` is safe for several threads; `TesseractEngine` is one per thread, with no shared state (`worker-ocr-local`, D1–D3). `Worker.run` parses the arguments, checks `eng.traineddata`, initializes one engine and exits.
- `common` has the SQS and S3 code (`sqs-s3-plumbing`): `AwsClients` (region, one credentials source, `RetryMode.STANDARD`), `Queues` (send, the one receive method with the receive count, delete, `setVisibility`, `release`, `findQueueUrl`), `Storage` (upload a file, read, delete a folder), `AwsErrors` (expired credentials, permanent access failure, missing queue). `Queues` and `Storage` keep no state but the SDK client, so threads can share them.
- The test code of `common` has `FakeSqs`, `FakeS3` and `AwsTestRun`; `local-app` already uses them through the test JAR of `common` (`client-aws-wiring`, D6).
- The SQS reference lists, for `ChangeMessageVisibility`, the errors `MessageNotInflight` and `ReceiptHandleIsInvalid` (HTTP 400), and for `DeleteMessage` the error `ReceiptHandleIsInvalid`; it does not say which code an expired receipt handle gives (0021).

## Goals / Non-Goals

**Goals:**
- The worker runs its main loop against the real SQS and S3 from the student's computer, with `credentials=profile`.
- Every step of 0007's order, and every rule of 0021, is tested locally on the fakes, and then on AWS.

**Non-Goals:**
- The manager's heartbeat, and a worker that terminates itself (`scaling-and-lifecycle`).
- The worker's command line on EC2, `eng.traineddata` in the cloud, the instance type, what runs after the worker exits, and the measurement (`ec2-deployment`, P1).
- The product names of the worker queue and the results queue (`manager-core`).

## Decisions

### D1. Classes

All in `worker`, except where noted.
- `WorkerArguments` (extended): the six settings, `ocr.tessdata`, `credentials` (a `CredentialsSource`, 0009), `queue.worker` and `queue.results` (0011).
- `ImageTaskHandler`: handles one received image task on one thread, from the receive count check to the delete or release (D3). It gets `Queues`, `Storage`, the bucket, the two queue URLs, an `ImageProcessor` and the `Extender`. It is the unit that the local tests drive.
- `Extender`: the one scheduler thread that extends the visibility timeouts (D5).
- `ProcessingLoop`: the `Runnable` of one processing thread: receive → `ImageTaskHandler` → again, and the handling of a failed AWS call (D6).
- `WorkerStop`: the shared signal that a failure that will not change has happened (D6), with its reason.
- `Worker.run`: startup (D2), starting the threads (D4), waiting for `WorkerStop`, and the exit status.
- In `common`: `Storage.uploadText`, `Queues.createWorkerQueue` and `Queues.createQueue`, `AwsClients.requireCredentials` for the instance profile, and `AwsErrors.isReceiptHandleError` (D7).

Alternatives: putting the handling of a message inside `ProcessingLoop` — the order of 0007 could then be tested only through a running thread; one class per outcome — three small classes for one `switch`.

### D2. Startup

Order, each step only if the one before it succeeded:
1. Parse the arguments (`WorkerArguments`). A settings error prints and exits with status 1 (existing behavior, extended with `credentials`, `queue.worker`, `queue.results`).
2. Check that `eng.traineddata` is in the folder (0014, existing).
3. Check the credentials of the chosen source once (0009, "No credentials at the worker's startup"). The message names the source, and for the file the profile. No key is printed.
4. Create one `SqsClient` and one `S3Client` with `AwsClients` and the chosen source (0009, 0020). They are shared by all threads.
5. Initialize 2 engines (0021). A failure prints and exits with status 1, before any receive.
6. Start the threads (D4).

Why this order: every check that needs no network comes first; the engines, which are the slowest step and use the most memory, come after the credentials, so a mistake in the setup shows in seconds.

The worker never checks that the queues exist at startup: the first receive does (D6). Alternative: a `getQueueUrl` per queue at startup — two more calls whose answer the first receive gives anyway.

### D3. Handling one image task

`ImageTaskHandler.handle(Received)`:
1. If the receive count is greater than 3: send `OcrResult` error `failed after 3 attempts`, then delete. Nothing else (0007).
2. Register the message with the `Extender` (D5).
3. `ImageProcessor.process(link)`.
4. By the outcome:
   - Success: upload the text to `tasks/<task ID>/texts/<line number>.txt` (0006, "The key of a text object") as UTF-8, with `text/plain; charset=utf-8`; send `OcrResult` success with that location; remove the message from the `Extender`; delete.
   - Permanent error: send `OcrResult` error with the description; remove from the `Extender`; delete.
   - Transient error: log the link, the task ID, the line number and the reason; remove from the `Extender`; release (0007, 0013).

The upload and the send come before the delete, so that a crash in between creates a duplicate and never a lost result (0007). The message is removed from the `Extender` before the delete or the release, and the removal returns only after any extension of it in progress has ended (D5), so no extension can follow a release and hide the message again for 60 seconds.

An image task's fields are already validated when it is decoded (0005, `message-protocol`), so the handler does not check them again.

### D4. Threads (0021, "The processing threads")

- 2 processing threads, each running a `ProcessingLoop` with its own engine and its own `ImageTaskHandler`. Each thread receives one message at a time and handles it to the end.
- Shared by the threads: the SDK clients, `Queues`, `Storage`, `ImageDownloader` (and its `HttpClient`), the `Extender`, `WorkerStop`. All are safe for several threads (`sqs-s3-plumbing` D1, `worker-ocr-local` D2, and D5 below).
- Not shared: the engine (`worker-ocr-local`, D3), and the message in hand.
- The number of threads is a constant in `Worker`, with the reason and the pointer to `ec2-deployment` in a comment.

Alternatives (0021): one receiving thread and a pool — a received message waits in memory, and needs extending before it is processed; one thread — a slow download stalls the worker; `availableProcessors()` — 24 engines on the student's computer; a worker argument — one more argument before the instance type is chosen.

### D5. The Extender (0021, "Extending the visibility timeout", "A worker that is stuck")

- One `ScheduledExecutorService` with one thread, running one round every 20 seconds with `scheduleWithFixedDelay`. In a round, it sets the visibility timeout of each registered message to 60 seconds (0007).
- The registry: a `ConcurrentHashMap` from a handle to an entry (queue URL, receipt handle, link, task ID, line, start time, and a `stopped` flag). It is shared by the processing threads and the scheduler, so it is a structure that is safe for concurrent use (0021).
- Each entry has its own lock. The round takes an entry's lock, skips it if it is stopped, and extends it. `remove(handle)` takes the same lock, sets `stopped` and removes the entry. So a removal returns only when no extension of that message is running, and none will start; and one slow extension does not block the other processing thread's removal of its own message.
- The round catches every `Throwable` of each entry, and the round as a whole is wrapped in a catch of every `Throwable` that logs it (0021). Without it, one exception would cancel every later round of the `ScheduledExecutorService`, silently, and no message would be extended again.
- The classification of a failed extension:
  - `AwsErrors.isReceiptHandleError` (D7): logged at warning level as an expected race, with the line of the message; the entry is removed, because a message whose handle is no longer valid cannot be extended again. Never a stop of the worker (0021).
  - A failure that will not change (D6): `WorkerStop.stop(reason)`.
  - Anything else: logged, and the entry stays for the next round.
- An entry older than 5 minutes is removed by the round itself, with an error that names the link, the task ID and the line number (0021). The thread that holds it is not interrupted: a thread stuck in native OCR may not respond, and an interrupt would only make the download of a healthy image fail. If that thread does return later, its result is a harmless duplicate (0007), and its delete or release may fail on its old receipt handle, which D6 logs.
- The interval (20 seconds), the timeout (60 seconds) and the limit (5 minutes) are parameters of the constructor; the product passes the constants of 0007 and 0021, and the local tests pass milliseconds.

Alternatives: one lock for the whole registry — a removal would wait for the whole round, including the other message's network call; `scheduleAtFixedRate` — after a slow round, runs would bunch up; one extender per processing thread — rejected in 0021.

### D6. Failed AWS calls (0021, "A failed call that may succeed later", "A failure that will not change")

Every SDK exception that reaches `ProcessingLoop`, `ImageTaskHandler` or the `Extender` is first checked with `AwsErrors`:
- A failure that will not change: `AwsErrors.isQueueMissing` (the worker queue or the results queue), or `AwsErrors.isCredentialsOrAccessFailure`. The thread calls `WorkerStop.stop(reason)` and ends. `Worker.run` wakes up, logs one message by the reason, interrupts the processing threads, waits for them up to 5 seconds, shuts down the `Extender`, closes the SDK clients, and returns status 1. Engines whose thread has ended are closed; a stuck one is left to the end of the process. Nothing is released: the messages return by their visibility timeout (0007).
- An error of a receipt handle (`AwsErrors.isReceiptHandleError`), in an extension, a release or a delete: logged, never a stop (0021). It is checked before the rule above, so that no future change of the codes of a failure that will not change can catch it.
- Anything else:
  - A failed receive: log the class and message of the exception, and wait 20 seconds before the next receive of that thread, through a `Sleeper` that the tests replace (as the client's loop, 0020).
  - A failed upload or send: log, remove from the `Extender`, release, go on. If the release fails too, log it: the message returns by its timeout.
  - A failed delete or release: log and go on.
- An unknown exception in `ImageProcessor` (not an `IOException`, an unresolved address, a timeout, an `ImageError` or out of memory) is still a transient error (0007), and is logged there with its stack trace (P3). A recognized error is logged without one.
- Any other `RuntimeException` or `Error` out of the handler (a bug): log it with its stack trace, remove the message from the `Extender`, try to release it, and go on. The thread never dies on one message; `ImageProcessor` already turns every error of an image into an outcome.

A worker stopped by Ctrl+C or killed: no shutdown hook. Its messages return by their visibility timeout (0007). A hook that releases the messages would not run on a hard kill or an instance that is terminated, which is the reason 0008 rejected "code that cleans up at the moment of a crash".

### D7. Additions to `common`

- `Storage.uploadText(S3Location, String)`: `putObject` with the UTF-8 bytes and the content type `text/plain; charset=utf-8` (0006). Alternative: write a temporary file and use `upload(location, Path)` — a file on the disk per image for nothing.
- `Queues.createWorkerQueue(String name)`: creates a queue with the visibility timeout of 60 seconds, next to the constant of the shared input queue; `Queues.createQueue(String name)`: with the default timeout, for the results queue (0001, "Creating the worker queue before the manager exists"). Both take a full name.
- `AwsClients.requireCredentials` for `INSTANCE_PROFILE` (0009): `InstanceProfileCredentialsProvider.resolveCredentials()` once; an `SdkClientException` becomes `MissingCredentialsException` with a message that names the instance profile `LabInstanceProfile`. A package-private overload takes the provider, as for the file, so that no test calls the real metadata service.
- `AwsErrors.isReceiptHandleCallError(Throwable)`: `isReceiptHandleError`, and also `InvalidParameterValue`, which the real SQS gave in task 9.1 for an extension with the handle of a deleted message (0021). Used only by an extension, a release and a delete; nowhere else.
- `AwsErrors.isReceiptHandleError(Throwable)`: true for an AWS error with the code `ReceiptHandleIsInvalid` or `MessageNotInflight` (the SQS reference, 0021), or the code that task 9.1 records for an expired receipt handle. The set is documented like `EXPIRED_CREDENTIALS_CODES`, with where each code comes from. A test proves that none of its codes is recognized by `isQueueMissing` or `isCredentialsOrAccessFailure`.

### D8. Local tests

- `worker` gets the test JAR of `common` with scope `test` (as `local-app`, `client-aws-wiring` D6).
- `ImageTaskHandler` on `FakeSqs` and `FakeS3`, with the real `ImageDownloader` against the existing `TestServer` on `localhost`, and a fake `TextRecognizer`: each outcome, the receive count, the order of the calls, the text key and bytes, and every failure of D6 with `failNext`.
- `Extender` with milliseconds instead of seconds: the extensions requested of `FakeSqs`, the removal with no extension after it, the limit of 5 minutes, a round that throws an unexpected exception followed by a round that extends again, and an extension that fails with `ReceiptHandleIsInvalid` and with `MessageNotInflight`, after which the worker does not stop.
- `ProcessingLoop` and `Worker.run`: two threads on `FakeSqs`, the slow download of the spec, and the end by a missing queue (a `QueueDoesNotExistException` from the fake).
- The tests left from `worker-ocr-local` (P2), in `ImageDownloaderTest` and `TesseractEngineTest`.
- None of them needs AWS, credentials, or the internet; the tests that need `eng.traineddata` follow 0014.

### D9. AWS tests

`WorkerLoopAwsTest`, tagged `aws`, run with `mvnw.cmd -Paws-tests verify` (`sqs-s3-plumbing`, P3):
- It uses `AwsTestRun`: a run ID new in every run, the bucket `dsp-ocr-test-<run ID>`, and the queues `dsp-ocr-test-<run ID>-worker` (created with `createWorkerQueue`) and `dsp-ocr-test-<run ID>-results` (created with `createQueue`). Every queue and object it creates is deleted in `close()`, also when a test fails.
- The worker runs in the test's process, with `credentials=profile`, the region of `config/app.properties` and the run's bucket, against images served by `TestServer` on `localhost`.
- Cases:
  - A readable image (with the real engine, skipped without `eng.traineddata`, 0014).
  - A 404.
  - A 503 on every attempt, which ends with `failed after 3 attempts` by the real receive count.
  - A recognizer that takes 70 seconds, with no second receive of its message.
  - The codes of a receipt handle on the real SQS: an extension after the message was deleted, and an extension with the receipt handle of an earlier receive after the message was received again. The test records both codes in `docs/experiments/aws-environment-test.md` and checks that `isReceiptHandleError` recognizes them. If a code is not in the set, stop and report it, as the workflow requires; do not add it alone.
  - Deleting the worker queue while the worker runs, after which the worker exits with status 1.
- Then the leftovers check (`-Paws-leftovers`) finds nothing with the prefix `dsp-ocr-test-`.

### D10. `code-examples/` and this design

`SendReceiveMessages.java` creates its client with a hard-coded region and the SDK's default chain of credentials. The worker follows 0009 instead: the region from the settings, one source chosen by `credentials`. The calls themselves (`receiveMessage`, `sendMessage`, `deleteMessage`) follow the example, through `Queues`.

### Failure cases

- A worker dies in the middle of a message: the message is not deleted, the extension stops with the process, and the message returns after at most 60 seconds (0007).
- A crash between the upload and the send: an orphaned text object, overwritten by the next attempt for the same line (0006) or deleted with the task folder.
- A crash between the send and the delete: a duplicate result, harmless (0007).
- An image that crashes the process every time: ends after 3 receives with `failed after 3 attempts` (0007).
- A worker that stalls (a hung OCR): the limit of 5 minutes (0021).
- The scheduler's own failure: caught and logged in every round, so the extensions never stop silently (0021).
- An extension that races a delete or a release: an error of a receipt handle, logged, harmless (0021).
- Broken communication with SQS or S3: the SDK's 3 attempts, then D6.
- The manager is dead: the worker notices only when its queues are deleted (D6). Watching the heartbeat is `scaling-and-lifecycle`.
- A message of another type in the worker queue: logged and deleted by the receive method (0012).

### Scalability and threads

- Threads of one worker: 2 processing threads, 1 scheduler thread, the main thread waiting on `WorkerStop`, and the internal threads of `HttpClient` and of the SDK.
- Shared state: only the `Extender`'s registry, a `ConcurrentHashMap` with a lock per entry, and `WorkerStop`. Everything else that is shared keeps no state.
- Memory: about 125 MB per engine in the experiment (one engine); 2 engines, measured in `ec2-deployment` against `nano` and `micro` (P1).
- Calls to AWS per image: one receive (plus empty receives while the queue is empty, one per 20 seconds per thread), one upload, one send, one delete, and one extension per 20 seconds of processing. A failure to decode costs one more delete.
- More workers scale with no change: they all receive from the same worker queue, and SQS gives each message to one of them at a time (0001).

## Risks / Trade-offs

- [The values 60/20 seconds, 5 minutes and 2 threads are not measured] → They are constants in one place, and the measurement is a task of `ec2-deployment` (P1).
- [A thread stuck in OCR is lost until the worker exits] → Logged; the task still finishes (0021).
- [An S3 or SQS outage longer than three attempts turns lines into `failed after 3 attempts`] → Accepted in 0021, by 0007's reasoning: the task must finish.
- [The code of an invalid receipt handle is not documented] → Recorded on AWS by task 9.1: `InvalidParameterValue`, decided in 0021.
- [The AWS test of the extension takes about 70 seconds] → It runs only on request.
