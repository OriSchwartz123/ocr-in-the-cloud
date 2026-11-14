# Proposal

## Why

The client and the worker run against the real SQS and S3 (`client-aws-wiring`, `worker-loop`), but nothing connects them: `Manager.run` loads its settings and exits. This is item 7 of `docs/roadmap.md`: the manager receives tasks from the shared input queue, splits each into image tasks, collects the OCR results by line number, writes the summary file and sends the done message, run on the local computer, without EC2.

## What Changes

- The manager's arguments: the six settings, `credentials` (0009), and `manager.clients.n` and `worker.files.n` (0004); a check of its credentials at startup (0009).
- At startup: the manager ID, a UUID, and the queues `dsp-ocr-worker-<manager ID>` and `dsp-ocr-results-<manager ID>` (0001); the shared input queue is created if it does not exist (0022).
- The threads (0022): an input thread and a results thread that only receive, and hand the work to a pool keyed by the task ID, in the approach of the `ActorThreadPool` of the Reactor pattern, with min(manager-clients-n, 4) threads: the work of one task runs in sequence, and different tasks run in parallel. The split of a file is handed over in jobs of 50 links. The work: splitting the input file and sending the image tasks; recording a result; and, when every line has a result, the summary file and the done message. One scheduler thread extends the task messages.
- The main work (0001, 0005, 0006, 0007, 0017):
  1. Receive from the shared input queue only when there is free capacity, with `NewTask` and `Terminate` as the two types that the queue carries (0012). A `Terminate` is never deleted as a message that fails to decode; a test proves it.
  2. Extend each task message every 20 seconds until it is deleted (0007).
  3. Split the input file by the rule of 0023, one function in `common` that the client uses too, and send one image task per link, one `SendMessage` each (0022).
  4. Record each OCR result by task ID and line number, then delete it; a duplicate replaces its line (0005, 0007).
  5. When every line has a result: write `tasks/<task ID>/summary.jsonl` (0006), send the done message, then delete the task message (0007).
  6. A response queue that no longer exists does not stop the manager: it deletes the task folder and the task message, and goes on (0001, 0006, 0022); a test proves it.
- The rule of 0008 for a `terminate` message by its send time. The shared receive method also returns `SentTimestamp`. The launch time comes from one interface; in this change its source is the start of the manager process, by the computer's clock, and `ec2-deployment` replaces it with the launch time of the instance (0022).
- An input file that does not exist ends its task at once, and one that cannot be read ends it after 3 receives, with a done message that carries an error and no summary file (0005, 0022). The client prints the error, cleans up as after a successful run, and exits with status 1 (0020).
- A missing shared input queue, like the manager's own queues, stops the manager with status 1 (0022).
- The part of 0008's shutdown that needs no EC2, on a `terminate` sent after the launch (P1).
- The worker's `Extender` moves to `common`, with no change to the worker's behavior; the worker's tests do not change, and pass (0022).
- The client rejects an input file with no links at startup, with the function of `common` (0023).
- Code from `sqs-s3-plumbing` and `worker-loop` is used as is: `AwsClients`, `Queues`, `Storage`, `AwsErrors`, `QueueNames`, `MessageCodec`, `SummaryLineCodec`, `FakeSqs`, `FakeS3`, `AwsTestRun`.
- Tests: local tests of every step on `FakeSqs` and `FakeS3`, with a test that plays the worker; **[AWS]** tests of the manager against the real SQS and S3 from the local computer, with a prefix unique to the run and the leftovers check.

## Decisions and open questions

- Implements: 0001, 0004, 0005, 0006, 0007, 0008, 0009, 0012, 0017, 0020, 0022, 0023. The student's answers are all recorded; no question of this proposal is open.
- The student's answers to the questions of this proposal:
  - The design questions are recorded in `docs/decisions/`:
    - Q1 (the receiving threads only receive, and a pool keyed by the task ID does the work, in sequence per task; changed by the student from the recommendation, which had the input thread split the file and no sequence per task) and Q1.1 (min(manager-clients-n, 4) threads; the split in jobs of 50 links): 0022, "The threads".
    - Q2 (the line number in the file, blank lines skipped, `\r` and the final empty text not lines, spaces and tabs cut; the client rejects a file with no links and the manager still finishes such a task; added by the student: the rule is one function in `common`, used by both): 0023, "Blank lines and the line numbers" and "An input file with no links".
    - Q3 (strict UTF-8 per line, an error line for a line with invalid bytes, the byte order mark removed, no change to the records): 0023, "Decoding".
    - Q4 (a UUID per manager; `dsp-ocr-worker-<ID>` and `dsp-ocr-results-<ID>`): 0001, "The names of the worker queue and the results queue".
    - Q5.1 (the manager's own arguments `manager.clients.n` and `worker.files.n`): 0004, "How the manager gets the two values". Q5.2 (the check of the credentials, as the worker): 0009, "No credentials at the manager's startup".
    - Q8 (the extender moves to `common`, general, with no limit for the manager; the worker's tests do not change and pass): 0022, "Extending the task messages".
    - Q9 (the rule of 0021; added by the student: a missing response queue never stops the manager, and a test proves it) and Q9.4 (a missing shared input queue stops the manager with status 1, since only the cleanup script deletes it, at the end of a session): 0022, "Failed calls".
    - Q6 (one interface for the launch time: the start of the process in this change, the launch time of the instance in `ec2-deployment`; no new message type, and 0008 does not change): 0022, "The launch time". The student first chose a message sent to the manager's own results queue at startup; it was dropped after two problems were found: the message has no type that the one receive method would accept (0012), and on EC2 it is sent only after the instance has booted, so a `terminate` sent meanwhile would be ignored, against 0008.
    - Q14.1 (a): the done message carries a summary file or an error description: 0005, "A task that could not be processed". Q14.2 (a): a missing key ends the task at once; a failed read is released, and ends the task after 3 receives: 0022, "An input file that cannot be read". Q14.3 (a): the client cleans up as after a successful run, since there is nothing to debug, and exits with status 1: 0020, "A done message with an error". Q14 was added at the student's request.
    - Q10.1 (the new receipt handle, no second split), Q10.2 (no receive count check for a task the manager can read): 0022.
    - Q11 (logged and deleted): 0022, "A result that matches no image task".
    - Q12 (`tasks/<task ID>/summary.jsonl`): 0006, "The key of the summary file".
    - Q13 (one `SendMessage` per line, since the pool keeps it from blocking the receive): 0022, "Sending the image tasks".
  - The process question Q7 is recorded below as P1.
- Closes in `docs/open-questions.md`: "Which threads, and what is the role of each one?" (Manager); "Blank lines and a final line break in the input file" and the question on summary lines that cannot be written as UTF-8 (manager-core). 0019's input file with no links is closed by 0023.
- Opens nothing in `docs/open-questions.md`: Q1.1, Q6, Q9.4 and Q14 were opened and answered in this proposal.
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

## Capabilities

### New Capabilities

- `manager`: receiving tasks when there is free capacity, extending the task messages, splitting a task into image tasks, collecting the results by line number, the summary file, the done message, the rule of a `terminate` message's send time, the shutdown on `terminate` without EC2, and the manager's failures. Planned in `docs/roadmap.md`; no existing capability covers the manager.

### Modified Capabilities

- `message-protocol`: the types that each queue carries; the receive also returns the send time; the names of the worker queue and the results queue; the done message with an error.
- `storage-layout`: the key of the summary file; one line per line of the input file that is not blank.
- `system-settings`: the manager's arguments `credentials`, `manager.clients.n` and `worker.files.n`; the check of its credentials at startup.
- `build-and-packaging`: the manager's tests use the test JAR of `common`, and the manager has AWS tests. (Moving the extender to `common` changes no requirement.)
- `local-application`: an input file with no links is rejected at startup; a done message with an error stops the client.

## Out of scope

- EC2 and tags: launching workers, counting instances, the global instance cap and the per-manager worker cap, the formula of 0003 and the periodic check, the heartbeat and its tag, the `shutting-down` tag and the "marked for shutdown" tag, terminating workers and terminating the manager's instance. No call to EC2. These belong to `ec2-deployment` and `scaling-and-lifecycle` (items 9 and 10).
- Shutdown because of no clients, and its waiting time (open in `docs/open-questions.md`, Parameters).
- Running the client, the manager and the worker together: `local-integration` (item 8).
