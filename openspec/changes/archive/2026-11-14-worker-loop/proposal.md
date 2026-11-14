# Proposal

## Why

The worker can process one image (`worker-ocr-local`), and `common` has the SQS and S3 code (`sqs-s3-plumbing`), but nothing connects them: `Worker.run` initializes the OCR engine and exits. This is item 6 of `docs/roadmap.md`: the full worker loop against the real SQS and S3, run on the local computer, so that `manager-core` can be built on a worker that already works.

## What Changes

- The worker's startup arguments:
  - `credentials=instance|profile`, the one source of the worker's credentials (0009, "The source of the credentials in the code"). `instance` is the default.
  - `queue.worker=<URL>` and `queue.results=<URL>`, the queue URLs of its manager's worker queue and results queue (0001; 0011, "The worker's queue URL arguments").
  - A check of the credentials of its one source at startup, whichever source it is (0009, "No credentials at the worker's startup").
- The worker's AWS clients, created by the shared `AwsClients` with the source of the argument (0009) and `RetryMode.STANDARD` (0020, "The retry strategy of every component").
- The main loop of 0007, through the shared receive method (0012):
  1. Receive an image task from the worker queue, with long polling and the receive count.
  2. Receive count greater than 3: send the error result `failed after 3 attempts`, delete the message, continue.
  3. Otherwise process the image with `ImageProcessor`, while the visibility timeout is extended every 20 seconds (0007).
  4. Success: upload the text to `tasks/<task ID>/texts/<line number>.txt` (0006, "The key of a text object"), send an OCR result with its location, then delete the message.
  5. Permanent error: send an error result with the short description (0013), then delete the message.
  6. Transient error: send nothing, release the message (visibility timeout 0), log the reason (0007, 0013).
- 2 processing threads in one worker, each with its own loop and its own OCR engine, and one scheduler thread that extends the visibility timeouts, with a limit of 5 minutes per message (0021).
- What the worker does when its own call to SQS or S3 fails (0021): a failure that may succeed later is logged and the worker goes on; a missing queue, expired credentials or a permanent access failure stop it with status 1; an error of a receipt handle in an extension is a harmless race.
- In `common`:
  - Uploading a text to S3 as UTF-8 bytes. `Storage` can now upload only a file.
  - Creating a worker queue with its visibility timeout of 60 seconds, and a queue with the default timeout, by a name the caller gives (0001, "Creating the worker queue before the manager exists").
  - Checking the credentials of the instance profile (0009).
  - Recognizing an error of a receipt handle (0021).
- Tests:
  - Local tests of the loop on `FakeSqs` and `FakeS3`, with a fake OCR engine. They need no AWS and no `eng.traineddata`.
  - **[AWS]** tests: the worker loop against the real SQS and S3, on the local computer, with images served by the test HTTP server on `localhost`, with a prefix unique to the run, and the leftovers check.
  - The tests left from `worker-ocr-local` (P2).

## Capabilities

### New Capabilities

None. Every requirement fits a capability that already exists.

### Modified Capabilities

- `worker`: the main loop, the receive count check, the order of upload, send and delete, extending and releasing, the threads, the limit per message, and the worker's handling of failed AWS calls.
- `system-settings`: the worker's `credentials` argument and its queue URL arguments; the check of the credentials at startup.
- `storage-layout`: the key and the encoding of a text object.
- `message-protocol`: creating the worker queue with its visibility timeout.
- `build-and-packaging`: the worker's tests use the test JAR of `common` (the fakes and `AwsTestRun`), and the worker has AWS tests.

## Decisions and open questions

- Implements:
  - 0001: the worker belongs to one manager, and gets the URLs of its worker queue and results queue at launch; creating the worker queue.
  - 0005: the image task and OCR result messages.
  - 0006: the text is uploaded to S3, and the message holds only its location; the key of a text object.
  - 0007: the order receive → process → upload → send → delete; the visibility timeout of 60 seconds extended every 20 seconds; long polling; the receive count check; releasing on a transient error.
  - 0009: the `credentials` argument of the worker, and its check at startup.
  - 0011: the worker's queue URL arguments.
  - 0012: the shared receive method, with the image task as the only type of the worker queue.
  - 0013: an error result only for a permanent error; transient errors are logged.
  - 0020: `RetryMode.STANDARD` for the worker's clients; the codes of expired credentials and of a permanent access failure.
  - 0021: the threads, the scheduler, the limit per message, and the worker's failures.
- The student's answers to the questions of this proposal:
  - The design questions are recorded in `docs/decisions/`:
    - Q1 (two worker-only arguments with the queue URLs; `_` stays in the allowed characters, because SQS allows it in a queue name): 0011, "The worker's queue URL arguments".
    - Q2 (a method in `common` that creates the worker queue by a name its caller gives): 0001, "Creating the worker queue before the manager exists".
    - Q3 (the worker checks its one source, whichever it is): 0009, "No credentials at the worker's startup".
    - Q4 (identical threads with an engine each), Q5 (the constant 2, checked again in `ec2-deployment` with the memory of `nano` and `micro`): 0021, "The processing threads".
    - Q6 (one scheduler thread; its task catches and logs everything; an extension that fails on a receipt handle is a logged, harmless race and never a failure that will not change; the set of registered messages is safe for concurrent use): 0021, "Extending the visibility timeout".
    - Q7 (a limit of 5 minutes per message): 0021, "A worker that is stuck".
    - Q8 (log and go on): 0021, "A failed call that may succeed later".
    - Q9 (stop with status 1, except an error of a receipt handle): 0021, "A failure that will not change".
    - Q10 (`tasks/<task ID>/texts/<line number>.txt`, UTF-8): 0006, "The key of a text object".
  - The process questions, Q11 and Q12, are recorded below as P1 and P2.
- Closes in `docs/open-questions.md`:
  - "Add tests for conditions the worker code classifies but no test covers?" (worker-loop): P2.
  - "Is one bytedeco `TessBaseAPI` instance safe to use from several threads...?" (Worker): does not arise with an engine per thread (0021).
  - "How many images in parallel, and on which instance type?" (Worker): 2 threads (0021). The instance type stays with "The CPU credit mode of t3 instances", for `ec2-deployment`.
  - "A worker that is stuck and not dead." (Worker): 0021.
- Moves: "The final visibility timeout value for the worker queue, after measurement." (Parameters) to `ec2-deployment` (P1).
- Opens in `docs/open-questions.md`:
  - The error code of an extension with an expired receipt handle (Verify in the lab): recorded by task 9.1.
  - What user-data does after the worker process exits (Worker): for `ec2-deployment`.
- The SQS documentation, read for 0021 ("Extending the visibility timeout"): `ChangeMessageVisibility` lists `MessageNotInflight` and `ReceiptHandleIsInvalid` (HTTP 400); `DeleteMessage` lists `ReceiptHandleIsInvalid`, and says that a delete with an old receipt handle succeeds but may not delete the message. Neither page says which code an expired receipt handle gives.
- Does not close: the source and version of `eng.traineddata`, and the CPU credit mode of t3 (Worker). Both belong to `ec2-deployment`.

### P1. The measurement moves to `ec2-deployment` (Q11)

- Context: 0013 said that this change measures the size limits again, and the open questions said that the number of threads and the final visibility timeout of the worker queue are set by measurement here. The instance type, which the measurement depends on, is chosen in `ec2-deployment`.
- Decision:
  - This change measures nothing. It keeps 60 and 20 seconds (0007), 10 MB and 25 million pixels (0013), and 2 threads (0021).
  - The measurement is a task of its own in `ec2-deployment` (`docs/roadmap.md`, item 9), on the chosen instance type: the time per image, the memory with 2 engines against `nano` and `micro`, and the size limits.
  - 0013's two mentions of `worker-loop` and the item in `docs/open-questions.md` now name `ec2-deployment`.
- Why: a 24-CPU Windows computer says little about a 2-vCPU instance, and Windows gives no process RSS in the runner.
- Options considered and rejected:
  - Measuring in this change on the student's computer: the numbers would not hold on the instance.
  - Measuring in this change on an EC2 instance launched by hand: EC2 is outside this change, and it adds a manual step.
- Consequences: the values of this change are starting values until item 9.

### P2. The tests left from `worker-ocr-local` are added (Q12)

- Context: the code classifies four conditions as transient by the default rule of 0007, with no test: a temporary file that cannot be created, an interrupted download, a closed engine, and a downloaded file whose size cannot be read. They were not named in the worker spec.
- Decision: a test for each, and a requirement of their own in the worker spec.
- Why: all four are cheap to test with the existing test server and a temporary folder, and the loop now reaches one of them (an interrupted download, when the worker stops its threads).
- Options considered and rejected:
  - A test only for the interrupted download: leaves three classified conditions with no test.
  - No test: the rule is covered by the test of "an exception on neither list", but the conditions themselves are not.
- Consequences: four more tests in `worker`.

### P3. Unknown exceptions are logged with a stack trace (found while applying)

- Context: `ImageProcessor` turns every exception into an outcome, so an unknown exception (a bug, for example) became a transient error with a one-line reason and no stack trace.
- Decision: an exception that is not recognized (not an `IOException`, an unresolved address or a timeout, in its cause chain) is logged with its stack trace in `ImageProcessor`, and is still a transient error. Recognized errors are logged without one. Decided by the student.
- Why: a stack trace is the only clue to a bug; a network error does not need one, and would fill the log.
- Rejected: a stack trace for every non-success outcome (a log full of stack traces for ordinary 503s and timeouts); none (a bug stays invisible).
- Consequences: `ImageProcessor` takes a log, and a test for each side.

## Out of scope

- Watching the manager's heartbeat, and a worker that deletes its manager's queues and terminates itself (0008). This needs EC2 tags, and belongs to `scaling-and-lifecycle` (`docs/roadmap.md`, item 10).
- Anything on EC2: the user-data command line of the worker, its `ocr.tessdata` value in the cloud, the source and version of `eng.traineddata`, the instance type and the CPU credit mode (`ec2-deployment`).
- The manager: the product names of the worker queue and the results queue, creating them, launching workers, and reading the results (`manager-core`).
- What happens on EC2 after the worker process exits (0021): `ec2-deployment`.
- The measurement (P1).
