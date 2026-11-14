# Proposal

## Why

The client and the worker run against the real SQS and S3 (`client-aws-wiring`, `worker-loop`), but nothing connects them: `Manager.run` loads its settings and exits. This is item 7 of `docs/roadmap.md`: the manager receives tasks from the shared input queue, splits each into image tasks, collects the OCR results by line number, writes the summary file and sends the done message, run on the local computer, without EC2.

## What Changes

- The manager's arguments: the six settings, `credentials` (0009), and `manager.clients.n` and `worker.files.n` (0004); a check of its credentials at startup (0009).
- At startup: the manager ID, a UUID, and the queues `dsp-ocr-worker-<manager ID>` and `dsp-ocr-results-<manager ID>` (0001); the shared input queue is created if it does not exist (0022).
- The threads (0022): an input thread and a results thread that only receive, and hand the work to a pool keyed by the task ID, in the approach of the `ActorThreadPool` of the Reactor pattern: the work of one task runs in sequence, and different tasks run in parallel. The work: splitting the input file and sending the image tasks; recording a result; and, when every line has a result, the summary file and the done message. One scheduler thread extends the task messages.
- The main work (0001, 0005, 0006, 0007, 0017):
  1. Receive from the shared input queue only when there is free capacity, with `NewTask` and `Terminate` as the two types that the queue carries (0012). A `Terminate` is never deleted as a message that fails to decode; a test proves it.
  2. Extend each task message every 20 seconds until it is deleted (0007).
  3. Split the input file by the rule of 0023, one function in `common` that the client uses too, and send one image task per link, one `SendMessage` each (0022).
  4. Record each OCR result by task ID and line number, then delete it; a duplicate replaces its line (0005, 0007).
  5. When every line has a result: write `tasks/<task ID>/summary.jsonl` (0006), send the done message, then delete the task message (0007).
  6. A response queue that no longer exists does not stop the manager: it deletes the task folder and the task message, and goes on (0001, 0006, 0022); a test proves it.
- The rule of 0008 for a `terminate` message by its send time. The shared receive method also returns `SentTimestamp`. How the manager gets its launch time is open (Q6).
- The part of 0008's shutdown that needs no EC2, on a `terminate` sent after the launch (P1).
- The worker's `Extender` moves to `common`, with no change to the worker's behavior; the worker's tests do not change, and pass (0022).
- The client rejects an input file with no links at startup, with the function of `common` (0023).
- Code from `sqs-s3-plumbing` and `worker-loop` is used as is: `AwsClients`, `Queues`, `Storage`, `AwsErrors`, `QueueNames`, `MessageCodec`, `SummaryLineCodec`, `FakeSqs`, `FakeS3`, `AwsTestRun`.
- Tests: local tests of every step on `FakeSqs` and `FakeS3`, with a test that plays the worker; **[AWS]** tests of the manager against the real SQS and S3 from the local computer, with a prefix unique to the run and the leftovers check.

## Decisions and open questions

- Implements: 0001, 0004, 0005, 0006, 0007, 0008, 0009, 0012, 0017, 0020, 0022, 0023.
- The student's answers to the questions of this proposal:
  - The design questions are recorded in `docs/decisions/`:
    - Q1 (the receiving threads only receive, and a pool keyed by the task ID does the work, in sequence per task; changed by the student from the recommendation, which had the input thread split the file and no sequence per task): 0022, "The threads".
    - Q2 (the line number in the file, blank lines skipped, `\r` and the final empty text not lines, spaces and tabs cut; the client rejects a file with no links and the manager still finishes such a task; added by the student: the rule is one function in `common`, used by both): 0023, "Blank lines and the line numbers" and "An input file with no links".
    - Q3 (strict UTF-8 per line, an error line for a line with invalid bytes, the byte order mark removed, no change to the records): 0023, "Decoding".
    - Q4 (a UUID per manager; `dsp-ocr-worker-<ID>` and `dsp-ocr-results-<ID>`): 0001, "The names of the worker queue and the results queue".
    - Q5.1 (the manager's own arguments `manager.clients.n` and `worker.files.n`): 0004, "How the manager gets the two values". Q5.2 (the check of the credentials, as the worker): 0009, "No credentials at the manager's startup".
    - Q8 (the extender moves to `common`, general, with no limit for the manager; the worker's tests do not change and pass): 0022, "Extending the task messages".
    - Q9 (the rule of 0021; added by the student: a missing response queue never stops the manager, and a test proves it): 0022, "Failed calls". Q9.4 is open below.
    - Q10.1 (the new receipt handle, no second split), Q10.2 (no receive count check for a task the manager can read): 0022.
    - Q11 (logged and deleted): 0022, "A result that matches no image task".
    - Q12 (`tasks/<task ID>/summary.jsonl`): 0006, "The key of the summary file".
    - Q13 (one `SendMessage` per line, since the pool keeps it from blocking the receive): 0022, "Sending the image tasks".
  - The process question Q7 is recorded below as P1.
- Closes in `docs/open-questions.md`: "Which threads, and what is the role of each one?" (Manager); "Blank lines and a final line break in the input file" and the question on summary lines that cannot be written as UTF-8 (manager-core). 0019's input file with no links is closed by 0023.
- Opens in `docs/open-questions.md` (manager-core): Q1.1, Q6, Q9.4 and Q14 below.
- Does not close: "Turn on 'Allow tags in instance metadata'" (Manager): tags are outside this change.
- No file said that `manager-core` is item 6 of the roadmap; every reference says item 7.

### P1. This change shuts the manager down on `terminate`, without EC2 (Q7)

- Context: the roadmap puts the manager's shutdown in `scaling-and-lifecycle` (item 10), but the shared input queue carries `Terminate` now, and 0008 requires that one sent after the launch starts the shutdown.
- Decision: on a `terminate` message sent after the launch, the manager starts the shutdown, then deletes the message; stops receiving from the shared input queue; finishes the tasks it has, up to their done messages; deletes its worker queue and results queue; and exits with status 0. The EC2 steps (the `shutting-down` tag, terminating the workers, terminating its instance) and the two other triggers (the tag, no clients) stay in `scaling-and-lifecycle`.
- Why: a local manager has a clean end, which `local-integration` (item 8) needs, and the rule of the send time has a use.
- Options considered and rejected:
  - A `terminate` sent after the launch is logged and deleted, with no shutdown: against 0008.
  - It is released, and waits for `scaling-and-lifecycle`: it returns after every release, to every manager, forever.
- Consequences: the procedure is built in two changes; terminating the workers is added between the last result and the summary later.

## Open questions

### Q1.1. The size of the pool, and how long one job of a task runs

- 0022 decides the pool keyed by the task ID. At most manager-clients-n tasks are active at once (0001), so at most that many actors have work at the same time. The work is waiting on the network (a `SendMessage` or an S3 call), not the CPU. The SDK's HTTP client keeps up to 50 connections by default.
- How the sequence per task is kept (the same in every option): a map from task ID to that task's queue of jobs, and a set of tasks that have a job running. Handing a job over adds it to its task's queue; if the task has no job running, it is marked as running and the pool gets one run of it. A run takes the first job of the queue and executes it; then, under the same lock, either gives the pool the next run of the same task, or, if the queue is empty, unmarks the task and removes its empty queue. So at most one thread runs a job of a task at any moment, the jobs run in the order they were handed over, and the lock passed between two jobs makes everything the first wrote visible to the second, so the state of a task needs no lock of its own.
- Q1.1.1. The size:
  - (a) Recommended. min(manager-clients-n, 4) threads.
    - Pros: more than manager-clients-n threads would never all have work; 4 lets 4 tasks advance in parallel on a manager instance of 2 vCPUs, since the threads mostly wait on the network; it stays far below the 50 connections, which the receiving threads and the extender also use; a large manager-clients-n from a client does not create a large number of threads.
    - Cons: with more than 4 active tasks, a task waits in the pool's queue for a free thread; its message is already received and extended, so it is not lost.
  - (b) manager-clients-n threads.
    - Pros: every active task always has a thread.
    - Cons: the number of threads is set by a client's argument, with no bound.
  - (c) A constant 2, the vCPUs of the likely instance types.
    - Pros: the smallest.
    - Cons: the work waits on the network, so 2 threads leave the CPU idle while tasks wait.
- Q1.1.2. The length of one job of splitting:
  - (a) Recommended. The splitting of a file is handed over in jobs of 50 lines: a job sends the image tasks of up to 50 links, then hands the next job of the same task to the pool.
    - Pros: the results of the same task, and the jobs of other tasks, run between two jobs. Without it, the results of a large file wait until its whole split has ended; the results queue has a visibility timeout of 30 seconds (0007), so a result that waits longer is received again, as a duplicate.
    - Cons: one more parameter, and the split is a chain of jobs and not one loop.
  - (b) The whole file in one job.
    - Pros: the simplest.
    - Cons: as above, for a file of more than a few hundred lines.

### Q6. The launch time: two points before the student's answer is recorded

- The student's answer: at startup, before there are workers, the manager sends a message to its own results queue, receives it, takes its `SentTimestamp` as its launch time, and deletes it. Why: both times come from the same clock, SQS's, and the code is the same on a local computer and in the cloud.
- Q6.1. The message has no type. The shared receive method decodes every message, and a message whose type is not one of the given types is deleted as a message that fails to decode (0012). The five types of 0005 do not include such a message.
  - (a) Recommended. A sixth message type, for example `startup-probe`, with the manager ID. The startup receive gives this type; the results thread gives only `OcrResult`, so a probe that was left (its delete failed) is logged and deleted by 0012.
    - Pros: the one receive method stays the only one; the message says what it is in the console.
    - Cons: changes 0005 and the `message-protocol` spec ("five message types").
  - (b) A fixed body that is not JSON, sent and received by a separate method of `Queues` that reads the attribute without decoding.
    - Pros: 0005 does not change.
    - Cons: a second receive method, against "one receive method for every consumer" (0012).
  - (c) A valid OCR result with a task ID that no task has.
    - Pros: no new code.
    - Cons: a fake result in a results queue, which misleads whoever reads it.
- Q6.2. It is not the launch time of the instance, which 0008 names. On EC2 the probe is sent after the instance has booted, user-data has run, the JAR has been downloaded and the JVM has started: tens of seconds, to be measured in `ec2-deployment`. A `terminate` sent in that window is judged as sent before the launch, and ignored, while 0008 says it shuts the manager down. The client that sent it also tags every manager instance as "marked for shutdown" (0008), so the manager still shuts down by the tag, but only if the tagging in `scaling-and-lifecycle` includes an instance that is still starting.
  - (a) Recommended. Accept it: 0008 is changed to "the startup time of the manager, by the SQS clock", and `scaling-and-lifecycle` must tag instances that are still starting (`pending`) too.
    - Pros: the student's answer, as is.
    - Cons: changes a decision; the shutdown in that window depends on the tag.
  - (b) The probe on a local computer, and the launch time of the instance on EC2.
    - Pros: exactly 0008.
    - Cons: two code paths, which the student's answer avoids.
- Minor: the probe adds about one second and three calls to the startup; if it is not received within 3 receives, it is a failure during startup, and the manager exits with status 1 (0022).

### Q9.4. A shared input queue that disappears while the manager runs

- The student's note on Q9 names only the manager's own queues (the worker queue and the results queue) as failures that will not change. The recommendation had the shared input queue too. Only the cleanup script deletes it (0001), at the end of a session, when it also terminates the instances (0008).
- Options:
  - (a) A failure that will not change: the manager stops with status 1.
    - Pros: the same reason as for its own queues: the queue will not come back, and every receive would fail.
    - Cons: tasks in hand are not finished.
  - (b) Not a stop: the input thread logs and receives again every 20 seconds; the tasks in hand finish, and the delete of their task messages fails and is logged.
    - Pros: the clients in hand get their done messages.
    - Cons: a manager that logs an error every 20 seconds, forever, until it is terminated.
  - (c) The manager creates it again.
    - Pros: the manager goes on serving.
    - Cons: a queue that the cleanup script deleted on purpose comes back.

### Q14. An input file that does not exist in S3, or cannot be read

- The protocol has no way to tell a client that its task failed (0005), and the manager does not check the receive count of a new task (0022). Without a decision, the client of such a task waits forever. A key that does not exist happens when the client deleted its folder after a done message of another manager (0001), when the cleanup script ran, or by a bug. A read that fails after the SDK's retries may succeed later.
- Q14.1. How the client is told:
  - (a) The student's preference. The done message has an optional error: exactly one of `summaryFile` and `errorDescription`, as in an OCR result (0005). The client prints the description, writes no output, and exits with status 1.
    - Pros: the client knows at once, and why; one message type for the end of a task.
    - Cons: changes 0005, the `message-protocol` spec, and the client (`local-application`, 0020).
  - (b) A new message type `task-failed` (task ID, error description), carried by the response queue beside the done message.
    - Pros: the done message stays as it is.
    - Cons: a sixth type (a seventh with Q6.1 (a)), and the client waits for two types.
  - (c) A summary file with one error line: line 1, with the S3 key as the link and the error as the description.
    - Pros: no change to the protocol or the client.
    - Cons: the output looks like a normal run with one failed image, the "link" is not an image, and the client exits with status 0.
  - (d) The manager logs it and deletes the task message, and sends nothing.
    - Pros: no change.
    - Cons: the client waits forever.
- Q14.2. Which failures, and when:
  - (a) Recommended. A key that does not exist ends the task at once with the error `input file not found: <bucket>/<key>`. A read that fails with a failure that may succeed later releases the task message; when the receive count of the task message is greater than 3, the task ends with the error `input file could not be read after 3 attempts: <exception class>`, as the worker does with an image (0007). A failure that will not change stops the manager (0022).
    - Pros: a transient failure gets another chance, and every task still ends.
    - Cons: a receive count check on the shared input queue, for this case only.
  - (b) Any failure of the read ends the task at once.
    - Pros: simple.
    - Cons: a short S3 failure ends a task that could have succeeded.
  - (c) Only a missing key ends the task; a failed read is released with no limit.
    - Pros: no receive count check.
    - Cons: a read that always fails is never answered.
- Q14.3. What the client does after such a message (only with (a) or (b) of Q14.1):
  - (a) Recommended. As after a successful run: it deletes the message, its response queue and its task folder; sends `terminate` if it was given (0020); prints the manager's description; exits with status 1.
    - Pros: nothing is left in AWS; the cause is in the message and in the manager's log.
    - Cons: nothing is left for debugging on the client's side.
  - (b) As after a failed HTML build (0020): everything is left for debugging.
    - Pros: the folder can be inspected.
    - Cons: the folder holds only the input file, or nothing, and the cleanup script must delete it.
- If the response queue no longer exists when the error is sent, the manager deletes the task folder and the task message, as for a done message (0001, 0006).

## Capabilities

### New Capabilities

- `manager`: receiving tasks when there is free capacity, extending the task messages, splitting a task into image tasks, collecting the results by line number, the summary file, the done message, the rule of a `terminate` message's send time, the shutdown on `terminate` without EC2, and the manager's failures. Planned in `docs/roadmap.md`; no existing capability covers the manager.

### Modified Capabilities

- `message-protocol`: the types that each queue carries; the receive also returns the send time; the names of the worker queue and the results queue. With Q14.1 (a), the done message with an error.
- `storage-layout`: the key of the summary file; one line per line of the input file that is not blank.
- `system-settings`: the manager's arguments `credentials`, `manager.clients.n` and `worker.files.n`; the check of its credentials at startup.
- `build-and-packaging`: the manager's tests use the test JAR of `common`, and the manager has AWS tests. (Moving the extender to `common` changes no requirement.)
- `local-application`: an input file with no links is rejected at startup. With Q14.1 (a), a done message with an error stops the client.

## Out of scope

- EC2 and tags: launching workers, counting instances, the global instance cap and the per-manager worker cap, the formula of 0003 and the periodic check, the heartbeat and its tag, the `shutting-down` tag and the "marked for shutdown" tag, terminating workers and terminating the manager's instance. No call to EC2. These belong to `ec2-deployment` and `scaling-and-lifecycle` (items 9 and 10).
- Shutdown because of no clients, and its waiting time (open in `docs/open-questions.md`, Parameters).
- Running the client, the manager and the worker together: `local-integration` (item 8).
