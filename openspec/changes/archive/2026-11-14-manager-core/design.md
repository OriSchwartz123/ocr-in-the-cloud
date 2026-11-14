# Design

Implements 0001, 0004, 0005, 0006, 0007, 0008, 0009, 0012, 0017, 0020, 0022 and 0023, and P1 of the proposal. Every question of the proposal is answered and recorded.

## Context

- `Manager.run` parses the six settings and exits (`project-skeleton`). `ManagerTest` checks only the settings.
- `common` (`sqs-s3-plumbing`, `worker-loop`): `AwsClients` (region, one credentials source, `RetryMode.STANDARD`, `requireCredentials` for both sources), `Queues` (create the input, worker, results and response queues; send; the one receive method with the receive count; delete; `setVisibility`; `release`; `deleteQueue`), `Storage` (`readBytes` with an empty result for a missing key, `uploadText` as UTF-8 with `text/plain; charset=utf-8`, `deleteFolder`), `AwsErrors` (missing queue, expired credentials, permanent access failure, receipt handle errors), `QueueNames`, `MessageCodec`, `SummaryLine` and `SummaryLineCodec`. `Queues` and `Storage` keep no state but the SDK client, so threads can share them.
- `Received` has the message, the receipt handle, the SQS message ID and the receive count, but not the send time; `Queues.receive` does not request `SentTimestamp`, and `FakeSqs` does not return it.
- The worker's `Extender` (`worker-loop`, design D5) depends on `WorkerStop`, `WorkerLog` and `ImageTask`, and always applies a limit per message.
- `Done` has a task ID and a summary file location, both required.
- The test code of `common` has `FakeSqs`, `FakeS3` and `AwsTestRun`; `local-app` and `worker` use them through the test JAR.
- The client already treats an empty summary file as zero lines, and accepts gaps in the line numbers, as long as they increase (`SummaryReader`, 0018).

## Goals / Non-Goals

**Goals:**
- The manager runs against the real SQS and S3 from the student's computer, with `credentials=profile`, and serves several tasks at once.
- Every rule of the `manager` spec is tested locally on the fakes, with a test that plays the worker, and then on AWS.

**Non-Goals:**
- Any call to EC2 (proposal, Out of scope). The manager here never launches a worker; on a local computer the worker is started by hand, or played by a test.
- Running the three components together (`local-integration`).

## Decisions

### D1. Classes

In `manager`:
- `ManagerArguments`: the six settings, `credentials`, `manager.clients.n` and `worker.files.n` (0004, 0009).
- `TaskActors`: the pool keyed by the task ID (D4, 0022).
- `Task`: the state of one active task: its ID, its current receipt handle, its response queue URL, the links still to send, the line numbers it expects, the results recorded so far, and the time of the next attempt to finish it. Only the jobs of its own task read or write it, so it has no lock (D4).
- `Tasks`: the active tasks by task ID (a `ConcurrentHashMap`, since jobs of different tasks add and remove entries at once), and the free capacity, a `Semaphore` with manager-clients-n permits (D5).
- `InputLoop` and `ResultsLoop`: the `Runnable`s of the two receiving threads (D3).
- `TaskJobs`: the jobs of a task: start (D6), send the next links (D6), record a result (D7), finish (D8).
- `LaunchTime`: the interface from which the manager gets its launch time, and its one implementation in this change, the start of the process (D9, 0022).
- `ManagerStop`: the signal of a failure that will not change, and of the shutdown on `terminate`, with the reason; it implements `FailureStop` (D10, D11).
- `Manager.run`: the startup (D2), the threads (D3), and the end (D11). As in `Worker`, a record `Environment` holds everything that a test replaces: the credentials check, the SDK clients, the queue names, the manager ID, the pause after a failed receive, the log, and the times of the extender and of the retries.

In `common`:
- `InputFile`: the rule of 0023, from the bytes of an input file to its lines, used by the manager and the client (D14).
- `Received` gets the send time; `Queues.receive` requests it (D12).
- `QueueNames.worker(managerId)` and `QueueNames.results(managerId)` (0001).
- `Extender`, moved from `worker` and made general, with the interfaces `Log` and `FailureStop` (D13, 0022).
- `CredentialsSource.fromArgument(value)`: the parsing of `credentials`, shared by `WorkerArguments` and `ManagerArguments`, with the same message, which never prints the value.
- `Done` with an optional error description (D16, 0005).

Alternatives: the actor pool in `common` — no other component needs it; a copy of the `credentials` parsing in the manager — two messages to keep the same.

### D2. Startup

Order, each step only if the one before it succeeded:
1. Take the launch time from `LaunchTime` (D9): in this change, the `Instant` at the start of `main`.
2. Parse the arguments. A settings error prints and exits with status 1, before any call to AWS.
3. Check the credentials of the chosen source once, with `AwsClients.requireCredentials`, the same call as the worker (0009). The message names the source; no key is printed.
4. Create one `SqsClient` and one `S3Client` with `AwsClients` (0009, 0020), shared by all threads.
5. Generate the manager ID, a UUID (0001).
6. Create the shared input queue with `Queues.createInputQueue` (idempotent, 60 seconds; 0022), then the worker queue with `createWorkerQueue` and the results queue with `createQueue`, named by `QueueNames` (0001).
7. Log the manager ID, the URLs of the three queues, manager-clients-n, worker-files-n and the launch time, so that a worker can be started by hand on a local computer.
8. Start the extender, the pool, the results thread and the input thread (D3).

A failure in step 6 is logged and exits with status 1 (0022): no task is in hand, so nothing is lost.

### D3. Threads (0022)

- The input thread: waits for free capacity (D5), receives from the shared input queue (`NewTask`, `Terminate`), and hands a new task to the pool as the start job of its task ID. A `terminate` it handles itself (D9).
- The results thread: receives from the results queue (`OcrResult`), and hands each result to the pool as a record job of its task ID.
- The pool (D4): runs the jobs.
- The extender thread: the `ScheduledExecutorService` of `Extender` (D13).
- The main thread: waits for `ManagerStop`, then ends the manager (D11).

Neither receiving thread ever does the work of a task, so a large file, or a slow S3 call, of one task never delays a receive (assignment p. 2: several clients in parallel).

Scalability: the threads are 2 receiving, 1 extender and the pool, whatever the number of clients (D4). A client costs a `Task` in memory, one entry per line of its input file; the manager never downloads a text (0006). The number of clients served at once is manager-clients-n (0001); more clients wait in the shared input queue, or are served by another manager (0015). Every receive is a long poll of 20 seconds (0007), so an idle manager makes about 6 calls a minute.

Alternatives (0022): one thread that receives from the two queues in turn; a thread per task; a plain pool with no sequence per task; the input thread splitting the file itself.

### D4. The pool keyed by the task ID (0022)

The approach of the `ActorThreadPool` of the Reactor pattern, with the task ID as the actor:
- A fixed pool of threads, a `ScheduledThreadPoolExecutor`, so that it can also run a job later (D8, D10).
- A map from task ID to that task's queue of jobs, and a set of the task IDs that have a job running. Both are changed only under one lock of `TaskActors`.
- `submit(taskId, job)`: under the lock, add the job to the end of the task's queue; if the task is not in the set, add it, and give the pool one run of that task.
- A run of a task: take the first job of its queue (under the lock), execute it (outside the lock), and in a `finally`, under the lock: if the task's queue has another job, give the pool the next run of the same task; otherwise, remove the task from the set and remove its empty queue from the map.

Why this keeps the sequence: a task is given to the pool only when it is not in the set, and it leaves the set only when its queue is empty, so at most one run of a task exists at any moment; each run executes one job, and the jobs leave the queue in the order they were added. The lock taken at the end of one job and at the start of the next also makes everything the first job wrote visible to the second (the Java memory model's rule for a monitor), so a `Task` needs no lock of its own. The next run goes to the end of the pool's queue, so the jobs of other tasks run in between, and one task cannot hold a thread for its whole split.

- Every job runs inside a catch of every `Throwable`, which logs it with the task ID and passes it to `ManagerStop.stopIfWillNotChange`. Without it, an exception in a job of a `ThreadPoolExecutor` would be kept in its `Future` and never seen, and, worse, the `finally` must always run, or the task would stay in the set and get no more jobs.
- The size: min(manager-clients-n, 4) threads (0022). At most manager-clients-n tasks have work at once, and the work waits on the network, not the CPU.
- The length of one job of the split: 50 links (D6, 0022).

Alternatives: a lock per `Task` and a flag for finishing — every piece of code that touches a task must remember the lock; an executor per task (`Executors.newSingleThreadExecutor` per task) — a thread per task, which 0022 rejects.

### D5. Tasks and the free capacity

- The input thread takes a permit of the `Semaphore` before each receive, so a full manager makes no receive at all. It gives the permit back itself when the receive returns nothing or a `terminate`. A new task carries its permit into its start job, and the job gives it back when the task is already active (0022), when the task is given up, or when the task message is deleted (D8).

Alternatives: a counter checked before the receive — a check and a receive that are not one step; with one input thread it would work, but the semaphore also makes the input thread wait without polling.

### D6. A new task: the start job and the send jobs

The start job, in the pool, for the task ID of the new task (0005, 0007):
1. If the task ID is already in `Tasks`: remove the old handle from the extender, put the new handle in the task, register the new handle, and give the permit back (0022). Nothing else.
2. (Done by the input thread when it receives the message, before this job is handed to the pool, so that the message is extended from its receive on, 0007, even while the job waits for a thread.) The task message is registered with the extender (D13), with the description `task <ID>`, and extended every 20 seconds.
3. Read the input file with `Storage.readBytes` (D16 for a key that does not exist or a read that fails).
4. `InputFile.parse(bytes)` (D14).
5. Create the `Task`, with every line number that is not blank as expected, the links in order as still to send, and the errors of the lines that are not valid UTF-8 already recorded (0023). Put it in `Tasks`.
6. If the task is already complete (no links, or only invalid lines), finish it now (D8). Otherwise hand the first send job of the task to the pool.

A send job sends the image tasks of the next 50 links, one `SendMessage` each (0022), and, if links are left, hands the next send job of the same task to the pool. A result of the same task, handed over meanwhile, runs between two send jobs, in the order of the task's queue.

Alternatives: the whole split in one job — the results of a large file would wait until the end of its split, longer than the 30 seconds of the results queue, and be received again (0022).

### D7. A result: the record job

On the results thread: receive with `OcrResult` as the only type (0012), and hand a record job to the pool, keyed by the result's task ID. The record job:
1. If the task ID is not in `Tasks`: log a warning and delete the message (0022).
2. If its line number is not expected by the task: log an error with the task ID and the line number, and delete it (0022).
3. Record it in the task, replacing an earlier result for the line (0005); only then delete the message (0007). A failed delete is logged: the result returns as a harmless duplicate.
4. If the task is now complete, finish it (D8), in the same job.

The last two results of a task are two jobs of the same task, so they run one after the other, and only the second sees the task complete: one summary file and one done message.

### D8. Finishing a task

In a job of the task:
1. Encode one `SummaryLine` per result, in line number order, each followed by `\n`, and upload the text to `tasks/<task ID>/summary.jsonl` with `Storage.uploadText` (0006, 0017). A `SummaryLine` is made from the `OcrResult` by copying its line number, link, success, location and description.
2. Send the done message, with that location, to the task's response queue (0005).
3. If the send fails because the response queue does not exist: log it, delete the task folder with `Storage.deleteFolder(bucket, "tasks/<task ID>/")`, and go on to step 4 (0001, 0006). This is checked before the classification of D10, so a missing response queue never stops the manager (0022). A failed folder delete is logged; the cleanup script removes what is left.
4. Remove the task message from the extender, then delete it from the shared input queue (0007), remove the task from `Tasks`, and give its permit back. The extender's removal returns only after any extension in progress has ended (D13), so no extension follows the delete.

A failure in step 1 or step 2, other than a missing response queue, leaves the task in `Tasks`, still extended; the pool's scheduler hands a finish job of the same task to the pool 20 seconds later (0022).

The order of 0008 for a shutdown (all results → terminate the workers → the summaries) is kept: this change has no workers to terminate, and `scaling-and-lifecycle` adds that step between the last result and its summary.

### D9. `terminate` and the launch time (0008, 0022, P1)

- The receive returns the send time of every message (D12). On a `Terminate`, the input thread compares it with the launch time:
  - Before the launch time: delete it, log that it was ignored and why, give the permit back (0008).
  - At the launch time or after it: start the shutdown in `ManagerStop`, then delete the message (0008: after the shutdown has started, so that it does not return to the queue), give the permit back, and end the input thread. No receive from the shared input queue follows (0008, step 2).
- `LaunchTime` is an interface with one method, which returns an `Instant` (0022). This change's implementation returns the `Instant` taken at the start of `main` (D2), by the computer's clock. `ec2-deployment` adds the implementation that reads the launch time of the manager's instance, by the AWS clock, and the manager's startup chooses it there (`docs/roadmap.md`, item 9). The rule and its tests do not change with the source: the tests give a `LaunchTime` of their own.
- On a local computer the comparison is between two clocks: SQS's for the send time, the computer's for the launch time (Risks).

Alternatives (0022): a message sent to the manager's own results queue at startup, whose `SentTimestamp` would be the launch time — it needs a message type that the one receive method accepts, and on EC2 it is sent only after the boot, so a `terminate` sent meanwhile would be ignored, against 0008; an argument given by hand; no rule locally.

### D10. Failed calls (0022)

`ManagerStop.stopIfWillNotChange(error)` classifies a failure, as `WorkerStop` does (0021):
- An error of a receipt handle (`AwsErrors.isReceiptHandleCallError`, in an extension, a release or a delete): logged, never a stop.
- A missing worker queue, results queue or shared input queue, expired credentials, or a permanent access failure: a failure that will not change. The reason is set, and the main thread ends the manager with status 1 (D11). The shared input queue is deleted only by the cleanup script, at the end of a session (0001, 0022).
- Anything else: logged with the exception's class; the manager goes on.

The send of the done message checks a missing queue before this classification: there it is the response queue (D8).

By call:
- A failed receive (either thread): wait 20 seconds, then receive again (0021's rule for the worker).
- A failed image task send: give the task up: remove it from the extender, release its message, remove it from `Tasks`, give the permit back. Its send jobs still in the queue find no task and do nothing. Results of the image tasks already sent arrive for a task that is not active, and are deleted (D7).
- A failed summary upload or done send: tried again (D8).
- A failed extension: the extender's rules (D13).
- A failed delete of the task message: logged; the message returns, another manager does the task again, and its second done message is the case of 0001.

Failure cases of the node:
- The manager dies: its task messages stop being extended and return to the shared input queue after at most 60 seconds, and another manager takes them (0008). Its own queues are left; their deletion by a worker or the cleanup script is outside this change (0008).
- The manager stalls in a job (a slow S3 read): only one thread of the pool waits; the receiving threads, the extender and the jobs of other tasks go on, so no task message returns by mistake.
- The extender thread stalls on a call: the SDK's timeouts and retries bound it; the round after it extends again (D13).

### D11. The end

The main thread waits on `ManagerStop`:
- A failure that will not change: log one message with the reason, interrupt the receiving threads, stop the pool, wait for them up to 5 seconds, close the extender, and return 1. The task messages in hand are neither released nor deleted: they return by their visibility timeout (0022).
- A shutdown on `terminate` (P1): wait until `Tasks` is empty (each task finishes through D8 as usual); then interrupt the results thread, stop the pool and the extender, delete the worker queue and the results queue, and return 0. A failure that will not change during the wait ends as above, with 1.

### D12. The send time in the receive

- `Queues.receive` requests `SentTimestamp` together with `ApproximateReceiveCount`. `Received` gets `Instant sentTime`, from the epoch milliseconds of the attribute. A message without it throws `IllegalStateException`, as for a missing receive count: it is requested in every call, so a missing value is a bug.
- `FakeSqs` records the send time of each message from a clock that a test can set, and returns the attribute when asked.
- The client and the worker get the new field and do not use it.

Alternative: a separate receive method for the manager — two receive methods against 0012's "one receive method for every consumer".

### D13. The extender in `common` (0022)

- `Extender` moves to `dsp.ocr.common`, with its behavior and its tests (0021): one scheduler thread, `scheduleWithFixedDelay`, a `ConcurrentHashMap` of entries with a lock each, a catch of every `Throwable` in each round, a receipt handle error as a harmless race.
- What changes:
  - `register(queueUrl, receiptHandle, description)` takes a description string. The worker builds it from the image task as before (`link …, task ID …, line …`); the manager gives `task <ID>`.
  - The limit is optional: the worker passes 5 minutes (0021); the manager passes none, so a task message is extended until it is removed (0001: SQS stops it after 12 hours).
  - The reaction to a failure that will not change is the interface `FailureStop`, with `stopIfWillNotChange` and `reason`; `WorkerStop` and `ManagerStop` implement it.
  - The log is the interface `Log`; `WorkerLog` extends it, so the worker's other classes do not change.
- `ExtenderTest` moves to `common` unchanged, plus one test of a registration with no limit. The other tests of the worker do not change, and pass.

### D14. `InputFile` in `common` (0023)

`InputFile.parse(byte[])`:
1. If the bytes start with `EF BB BF`, skip them.
2. Split the bytes at each `0x0A`. The part after the last `0x0A` is a line only if it is not empty. Lines are numbered from 1 in the file.
3. In each line, drop one `0x0D` at its end.
4. Decode each line with a UTF-8 decoder set to `CodingErrorAction.REPORT` (0018).
   - Invalid: the line becomes an invalid line, with its link built by decoding each valid run of bytes and writing each invalid byte as `\xNN` (two upper-case hex digits).
   - Valid: remove spaces and tabs at both ends. If nothing is left, the line is blank and is dropped; otherwise it is a link.
5. Return the links and the invalid lines, in line order.

Splitting before decoding is safe because the byte `0x0A` never appears inside a UTF-8 character of more than one byte. A strict decoder never returns an unpaired surrogate, so a link can always be written as UTF-8 (0023).

Alternatives: decoding the whole file and splitting the text — one invalid byte would fail the whole file; `String.lines()` — it also splits at a lone `\r`, which is not a line break in our files.

### D15. The client (0020, 0023)

- In `LocalAppArguments`, after the input file is checked to exist: read its bytes, and reject it if `InputFile.parse` returns no line, neither a link nor an invalid line. The message names the file and says that it has no links. The client only asks whether there is a line; it never uses the line numbers (0017).
- The waiting loop (0020, "A done message with an error"): a done message with an error description stops the client: it prints the description, writes no output, deletes the done message, its response queue and its task folder, sends `terminate` if it was given (0020), and exits with status 1. Its messages list nothing left in AWS, as after a successful run.

### D16. An input file that cannot be read (0005, 0022)

- `Done` gets an optional `errorDescription`, with exactly one of it and `summaryFile`, checked on creation as in `OcrResult` (0005, 0017).
- In the start job (D6, step 3):
  - The key does not exist: send a done message with `input file not found: <bucket>/<key>`, then the steps 3 and 4 of D8 (a missing response queue, the delete of the task message).
  - The read fails with a failure that may succeed later: if the receive count of the task message is greater than 3, the same with `input file could not be read after 3 attempts: <exception class>` (0022); otherwise release the message, remove it from the extender, and give the permit back.
  - A failure that will not change: D10.

### D17. Tests

Local, on `FakeSqs` and `FakeS3`, with no AWS and no network:
- In `common`: `InputFileTest` (every scenario of the three requirements of the input file in the `manager` delta, `samples/input-example.txt` as 24 links with the line numbers 1 to 24, `\xFF` in upper-case hex, a lone `\r` inside a line not a line break); `QueueNamesTest` (the names and the length of 66); `QueuesTest` (the send time in `Received`, a missing `SentTimestamp`); `FakeSqsTest` (the clock); `ExtenderTest` (moved, plus no limit); `MessagesTest` (the done message with an error, both, neither).
- `TaskActorsTest`: the jobs of one task run in the order they were handed over and never two at once, while jobs of two tasks run at the same time; a job that throws is logged and the next job of the same task still runs; a task leaves the map when its queue is empty.
- `ManagerArgumentsTest`: the scenarios of the `system-settings` delta.
- `ManagerLoopTest`, which runs the manager's threads on the fakes with a test that plays the worker:
  - The user's requirement on `terminate`: a `terminate` and a new task are both in the shared input queue; neither is logged or deleted as a message that fails to decode, and each is handled by its own rule.
  - One task end to end: image tasks, results in another order, a duplicate result, the summary file's key, content and order, the done message, and the delete of the task message after the done message.
  - The last two results of a task received together: one summary file and one done message.
  - Two tasks at once, with interleaved results; a task of 1,000 links whose results are recorded while its split goes on, and a second task served meanwhile.
  - The free capacity: with manager-clients-n 1, no receive from the shared input queue while a task is active; the second task after the first is done.
  - A late result, and a result for a line the task does not have.
  - A new task received again while active.
  - No links, and only invalid lines.
  - A missing response queue: the task folder is deleted, and the manager goes on and serves the next task (0022).
  - A missing input file; a failed read below and above 3 receives; a failed image task send; a failed done send tried again 20 seconds later, with a time that the test controls.
  - A missing results queue, and expired credentials: exit status 1.
  - A missing shared input queue: exit status 1.
  - The launch time from a `LaunchTime` that the test gives; a `terminate` sent before it ignored; at it and after it, a shutdown that finishes the active task, deletes the manager's queues and returns 0.
- `LocalAppArgumentsTest`: an input file with no links. `LocalApplicationTest`: a done message with an error.
- The existing tests of the worker and the client stay green after D12, D13 and D16.

Against AWS, on request only, from the student's computer (`build-and-packaging`, "The AWS tests run only on request"), with `AwsTestRun`: a prefix unique to the run, deleting what the run created even when a test fails, and the leftovers check at the end:
- `ManagerAwsTest`: the manager runs in the test's process with the test's `QueueNames`; the test uploads an input file with links on lines 1, 2 and 4 and a blank line 3, creates a response queue, sends a new task, plays the worker on the real worker queue, and checks the done message and the summary file in S3. Then a `terminate`: the manager returns 0 and its two queues are gone.
- A `terminate` sent to the test's input queue, then the manager started 3 seconds later: it is ignored and deleted, and the manager goes on. This checks the rule with the real `SentTimestamp` against the computer's clock, and the log records both times.

## Risks / Trade-offs

- [Two clocks on a local computer (D9)] → A `terminate` sent within the difference between the computer's clock and SQS's, around the startup, may be judged wrongly. The local tests give their own `LaunchTime`; the AWS test sends the `terminate` a few seconds before the manager starts. On EC2 both times come from AWS (`ec2-deployment`).
- [The extender moves out of the worker (D13)] → The worker's tests run unchanged against the moved class, and `mvnw.cmd clean verify` must be green before any manager code uses it.
- [A result that waits in the pool longer than 30 seconds] → It is received again from the results queue and recorded twice; harmless (0005). Jobs of 50 links keep the wait short (D6).
- [A task that never completes] → If the worker of a line never sends a result (for example, the worker queue was purged by hand), the task stays active and extended forever, and holds a place. The worker's receive count (0007) makes every image task end in a result; a stuck task is visible in the log. No timeout per task (0008, "A fixed timeout").
- [A new task that crashes the manager every time] → No receive count check for a task the manager can read (0022). Recorded in `docs/improvements.md`.
- [A bucket that was deleted (the cleanup script ran)] → `NoSuchBucket` is not a failure that will not change, so the read fails, the task is released, and after 3 receives it ends with an error (D16). Accepted: the cleanup script runs at the end of a session (0008).
- [One `SendMessage` per line] → A file of thousands of lines takes thousands of calls; they no longer block a receive (0022). Recorded in `docs/improvements.md`.

## Migration Plan

- The new `SentTimestamp` field changes no message body. The done message with an error is a new optional field: a client of the previous build would reject it as an unknown field, which is why 0012 requires one build for all components, and the cleanup script runs between versions.
- Rollback: revert the change.

## Open Questions

None. Every question of the proposal is answered and recorded in `docs/decisions/`.
