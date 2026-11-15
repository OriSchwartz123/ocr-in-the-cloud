# 0021 — The worker's threads and failures

- Status: accepted

## Context

0007 decides the order of the worker's steps, the visibility timeout of the worker queue (60 seconds, extended every 20 seconds), the receive count limit, and what the worker does with an error of an image; 0013 decides which errors of an image are permanent and which are transient. They do not decide how many images a worker processes at a time, how the extension is run, what happens when processing never ends, or what the worker does when its own call to SQS or S3 fails (0020 is the client's policy). Raised as Q4–Q9 in the `worker-loop` proposal.

### The processing threads

- The open question "How many images in parallel" gave a direction: several identical threads in a worker, each with its own loop and its own OCR engine. The engine was built for it (`worker-ocr-local`, design D3). A download may take up to 30 seconds (0013). The instance type of a worker is not chosen yet; the allowed types are `nano` to `large`, and t3 `nano`, `micro`, `small` and `medium` have 2 vCPUs. In the experiment, the process with one engine used about 123 MB (`docs/experiments/ocr-comparison.md`). Q4 and Q5.

### Extending the visibility timeout

- 0007 requires an extension every 20 seconds while a message is processed, and says that this needs an additional thread. The SQS reference lists, for `ChangeMessageVisibility`, the errors `MessageNotInflight` ("The specified message isn't in flight") and `ReceiptHandleIsInvalid` ("The specified receipt handle isn't valid"), both HTTP 400, and for `DeleteMessage` the error `ReceiptHandleIsInvalid`. It does not say which code an expired receipt handle gives. Q6.

### The code of an invalid receipt handle on AWS

- The AWS test of `worker-loop` (task 9.1, 2026-11-14) found, on the real SQS, that a `ChangeMessageVisibility` with the receipt handle of a message that was deleted fails with `InvalidParameterValue` (`SqsException`, HTTP 400), a code on no documented list. It also found that a `ChangeMessageVisibility` with the receipt handle of an earlier receive, after the message was received again, succeeds with no error; and the SQS reference says that a `DeleteMessage` with an old handle succeeds but may not delete the message.

### A worker that is stuck

- The download has timeouts (0013), but OCR has none. If a thread hangs in OCR, the extension keeps its message invisible forever, the line never gets a result, and the task never finishes. Q7.

### A failed call that may succeed later

- The SDK already makes three attempts in total (0020, "The retry strategy of every component"). After that the exception reaches the worker: in a receive, the upload of the text, sending a result, a delete, an extension or a release. Q8.

### A failure that will not change

- The worker queue or the results queue does not exist when the manager has shut down or the cleanup script has run (0001, 0008). Expired credentials happen only with `credentials=profile`; the instance profile renews its own. A permanent access failure is recognized by its code (0020). A retry cannot fix any of them. Q9.

## Decision

### The processing threads

- A worker runs 2 identical processing threads. Each receives one message, processes it with its own OCR engine, and handles it to the end: result, delete or release. No engine is shared between threads.
- The number is a constant in the code. It is checked again in `ec2-deployment`, on the chosen instance type, including the memory of `nano` (0.5 GB) and `micro` (1 GB) with 2 engines.

### Extending the visibility timeout

- One scheduler thread for the whole worker. A processing thread registers its message when it starts processing it, and removes it before it deletes or releases it. Every 20 seconds the scheduler sets the visibility timeout of every registered message to 60 seconds (0007).
- The set of registered messages is shared by the processing threads and the scheduler, so it is a structure that is safe for concurrent use. Removing a message returns only after any extension of that message in progress has ended, and no extension of it starts after that.
- The scheduler's task catches every exception and error, and logs it. An exception that leaves a task of a `ScheduledExecutorService` cancels every later run of it, silently, after which no message is extended.
- An extension of a message that was already deleted or released, or whose receipt handle is no longer valid, is an expected race between the scheduler and the processing thread. It is logged and does no harm. It is never a failure that will not change ("A failure that will not change" below). This holds for `MessageNotInflight`, `ReceiptHandleIsInvalid`, and the code that an expired receipt handle gives, which `worker-loop` records on AWS.

### The code of an invalid receipt handle on AWS

- `InvalidParameterValue` is a receipt handle error, but only for the three calls that take a receipt handle: an extension, a release and a delete. It is not recognized anywhere else, and it is not in the set of `isReceiptHandleError`; a separate method of `AwsErrors` recognizes it for those three calls.
- The same applies to the code that `MessageNotInflight` and `ReceiptHandleIsInvalid` give: all three are handled as in "Extending the visibility timeout".
- An extension or a delete with a handle of an earlier receive may succeed, and the worker does not try to detect it. This does not hurt correctness: an extension is bounded by the limit of 5 minutes per message ("A worker that is stuck"), and a delete that removes a message that another receive is processing causes at most a duplicate result, which is harmless because the manager records results by line number (0007).

### A worker that is stuck

- The scheduler stops extending a message once it has been processed for 5 minutes, and logs an error that names the link, the task ID and the line number. The message returns to the queue by its visibility timeout, and is processed again; after 3 receives it ends with `failed after 3 attempts` (0007).
- The stuck thread is not interrupted, and the worker goes on with its other thread.

### A failed call that may succeed later

- Any failure of a call to SQS or S3 that is not "a failure that will not change" is logged with the exception's class, and the worker goes on:
  - A failed receive: the thread waits 20 seconds before its next receive.
  - A failed upload or send: the message is released, so that it is processed again (0007).
  - A failed delete after the result was sent: logged. The message returns, and the duplicate result is harmless (0007).
  - A failed extension: logged, processing goes on, and the next round extends again.
  - A failed release: logged. The message returns by its visibility timeout.

### A failure that will not change

- A missing worker queue or results queue, expired credentials, or a permanent access failure (0020) stops the worker: every thread stops without finishing its message, one message that names the reason is logged, and the process exits with status 1. The messages in hand return by their visibility timeout (0007).
- An error of a receipt handle in an extension ("Extending the visibility timeout"), or in a release or a delete, never stops the worker.
- What runs on EC2 after the process exits is decided in `ec2-deployment`: user-data uploads the log to S3 and shuts the instance down, which terminates it (0024).

## Why

### The processing threads

- Identical threads with an engine each: the simplest to explain; a slow download stalls only its own thread, and no received message waits in memory.
- 2: the vCPUs of the likely instance types. A constant is the same on every computer, where the number of CPUs (24 on the student's computer) would start 24 engines.

### Extending the visibility timeout

- One scheduler: one more thread whatever the number of processing threads.
- Catching everything in the task: the `ScheduledExecutorService` documentation says that a task that throws suppresses its later runs. Without the catch, one bad extension would stop every extension, and every long image would be released by mistake after 60 seconds.
- A receipt handle error as harmless: it means that the processing thread got there first. Stopping the worker for it would kill a healthy worker on an ordinary timing.

### A worker that is stuck

- The task always finishes: a hung image costs at most 5 minutes and 3 attempts. 5 minutes is far above 30 seconds of download and about 0.25 seconds of OCR per image on t3.small.
- No interrupt: a thread in native OCR may not respond to it.

### A failed call that may succeed later

- The same rule as for an error of an image (0007): another attempt is cheap, and the receive count ends it after 3.
- An exited process on a running instance would still count as a worker for the manager's scaling, and do no work.

### A failure that will not change

- A retry cannot help, and every retry is a paid call. The queues of a dead manager will never come back.

### The code of an invalid receipt handle on AWS

- In these three calls the only parameter that can be invalid is the receipt handle: a wrong queue URL gives `QueueDoesNotExist`, and the visibility timeout is a constant that a test checks. So the code cannot hide another mistake there.
- A success with an old handle is not an error to handle: nothing in the worker depends on the extension reaching the right receive, and the limit and the duplicate-tolerant results bound the harm.

## Options considered and rejected

### The processing threads

- One receiving thread and a pool of threads with an engine each: a received message would wait in memory, and would need extending before it is processed; more code.
- One thread: a slow download stalls the worker, and one of the 2 vCPUs is idle.
- `Runtime.availableProcessors()` threads: follows the instance type, but starts 24 engines (about 3 GB) on the student's computer.
- A worker argument for the number of threads: one more argument, before the instance type is chosen.

### Extending the visibility timeout

- One extender per processing thread: no shared state, but one more thread per processing thread.

### A worker that is stuck

- The whole worker exits when a thread passes the limit: the other threads' messages return too, and what happens on EC2 after the exit is not decided yet.
- No limit: one hung image stops a task forever.

### A failed call that may succeed later

- The worker exits on any failure: see Why.

### A failure that will not change

- Log, wait and retry forever: paid calls for nothing.
- A missing queue as a normal end, with status 0: the process ended because something it needs is gone, which is an error for whoever reads the log.

### The code of an invalid receipt handle on AWS

- `InvalidParameterValue` as a code of a receipt handle error everywhere: in a call with other parameters it could mean another mistake, and the worker would call it a harmless race.
- Recognizing it by the text of the message ("receipt handle"): depends on AWS's wording, which can change without notice.
- No special handling: an extension that loses the race would be logged again every round, until the limit of 5 minutes.

## Consequences

### The processing threads

- 2 engines in memory. Measured in `ec2-deployment` (task 8.4, 2026-11-15): the peak memory of a worker process with 2 engines and the image of 25 million pixels was 315 to 326 MB on a `t3.micro` and 361 MB on a `t3.small` (`docs/experiments/ec2-measurement.md`), so 2 threads stay, and the number does not depend on the instance type. The worst case of 0013 (an image just under 10 MB) is the one that needs more: 730 MB more than an idle process, on the student's computer.

### Extending the visibility timeout

- The scheduler's catch has a test of its own: an extension that throws, followed by a round that extends again.
- A test proves that an extension that fails with a receipt handle error does not stop the worker.

### A worker that is stuck

- A stuck thread is lost until the worker exits. Its late result, if any, is a harmless duplicate (0007).

### A failed call that may succeed later

- An S3 or SQS outage longer than three attempts turns lines into `failed after 3 attempts`.

### A failure that will not change

- `ec2-deployment` decides what user-data does after the worker exits: 0024, "What user-data does after the process exits".

### The code of an invalid receipt handle on AWS

- A test on the real SQS records the codes (`docs/experiments/aws-environment-test.md`), and local tests prove that the code is handled in an extension, a release and a delete, and is not recognized by `isReceiptHandleError`, `isQueueMissing` or `isCredentialsOrAccessFailure`.
