# 0022 — The manager's threads and failures

- Status: accepted

## Context

0001 decides the manager's queues, 0007 the order of its steps and the extension of its task messages every 20 seconds, 0008 its shutdown, and 0012 what it does with a message that fails to decode. They do not decide how the manager's work is split between threads, how the extension is run, how the image tasks are sent, or what the manager does when its own call to SQS or S3 fails (0020 is the client's policy, 0021 the worker's). Raised as Q1, Q8, Q9, Q10, Q11 and Q13 in the `manager-core` proposal.

### The threads

- The manager receives from two queues, each with long polling of 20 seconds (0007), and must handle several clients in parallel (assignment p. 2). The work of a task (splitting the input file, sending the image tasks, recording the results, the summary file and the done message) can take long for a large file. If two threads could work on the same task, the last two results of a task could arrive together, both threads would see that every line has a result, and two summary files and two done messages would be sent. Q1.

### Extending the task messages

- The worker's extender (0021) is one scheduler thread with a registry that is safe for concurrent use, a catch of everything in each round, a receipt handle error as a harmless race, and a limit of 5 minutes per message. It was written for the worker only. Q8.

### Sending the image tasks

- The manager sends one image task per line (0005). SQS also has a call that sends 10 messages at once. Q13.

### Failed calls

- The SDK already makes three attempts in total (0020). After that the exception reaches the manager. Some queues belong to the manager (its worker queue and results queue), and the response queue belongs to a client, which deletes it after its first done message (0001). Q9.

### A new task that is already active

- A task message whose extension failed, or came late, becomes visible again, and the same manager can receive it while the task is still active. Q10.1.

### The receive count of a new task

- The worker ends an image task after 3 receives (0007), because an image can crash the process. The protocol has no message that tells a client that its task failed (0005). Q10.2.

### A result that matches no image task

- A result can arrive for a task that is no longer active in the manager (a late duplicate after the done message, or a task that was given up), or with a line number that its task does not have (a bug). Q11.

## Decision

### The threads

- The input thread and the results thread only receive. Each hands what it received to a pool of threads, keyed by the task ID: the approach of the `ActorThreadPool` of the Reactor pattern, in which the actor is the task ID.
- The work of one task runs in sequence, in the order it was handed over; the work of different tasks runs in parallel. The work handed over: splitting the input file and sending the image tasks; recording a result; and, when every line has a result, writing the summary file and sending the done message.
- A `terminate` message has no task ID, and is handled by the input thread itself (0008).
- One scheduler thread extends the task messages ("Extending the task messages" below). The heartbeat thread (0002) and the periodic check (0003) are added in later changes.
- The size of the pool is open (`docs/open-questions.md`).

### Extending the task messages

- The worker's extender moves to the shared module and becomes general: a description string instead of an image task, an optional limit per message (the worker keeps 5 minutes, the manager has none), and interfaces for the log and for the reaction to a failure that will not change. The worker's behavior and its tests do not change, and they pass.

### Sending the image tasks

- One `SendMessage` per line, with the existing method of the shared module.

### Failed calls

- The rule of 0021: a failed call that may succeed later is logged, and the manager goes on; a failure that will not change stops the manager: every thread stops, one message names the reason, and the process exits with status 1. The task messages in hand return by their visibility timeout to another manager (0008).
- The failures that will not change: the manager's worker queue or results queue does not exist; expired credentials; a permanent access failure (0020). Whether a missing shared input queue is one of them is open (`docs/open-questions.md`).
- A response queue that does not exist is not a failure that will not change: when the done message cannot be sent because of it, the manager ignores the error, deletes the task folder, deletes the task message and goes on (0001, 0006).
- An error of a receipt handle is never a failure that will not change (0021).
- By call:
  - A failed call during startup (creating the queues): exit with status 1, since no task is in hand yet.
  - A failed receive: wait 20 seconds and receive again.
  - Sending an image task fails: the task is given up: its message is no longer extended and is released, so that it is split again, and its place is freed.
  - Writing the summary file or sending the done message fails: the results are kept, the task message is still extended, and the step is tried again 20 seconds later.
  - Deleting a result fails: logged; the result returns as a harmless duplicate (0005).
  - Deleting the task message after the done message fails: logged; a second done message is handled by 0001 and 0006.
- What happens when the input file does not exist or cannot be read is open (`docs/open-questions.md`).

### A new task that is already active

- The manager keeps the task, uses the receipt handle of the new receive from then on, and does not split it again or take another place.

### The receive count of a new task

- The manager does not check the receive count of a new task it can read. The case of an input file that cannot be read is open (`docs/open-questions.md`).

### A result that matches no image task

- A result of a task that is not active is logged as a warning and deleted. A result with a line number that its task does not have is logged as an error and deleted. Neither changes any task.

## Why

### The threads

- Receiving only: a long poll, or a large file, of one task never stops the manager from receiving the tasks and the results of other clients (assignment p. 2).
- One task in sequence: only one thread at a time sees the state of a task, so exactly one thread sees that every line has a result, and exactly one summary file and one done message are sent. No lock is needed on the state of a task.
- Different tasks in parallel: a large file of one client does not delay the others.
- A pool and not a thread per task: the number of threads does not grow with the number of clients.

### Extending the task messages

- One implementation of the subtlest code in the project: the locking, the races and the catch, already tested on AWS in `worker-loop`.
- No limit for the manager: a large task can legitimately take long, as 0008 says of a fixed timeout at the client; SQS stops it after 12 hours (0001).

### Sending the image tasks

- No new code in the shared module, and each failure is about one message. The time it takes no longer blocks receiving, since it runs in the pool.

### Failed calls

- One rule for the two components that run on EC2.
- A missing response queue is expected: a task can reach two managers, and the client deletes its response queue after the first done message (0001).
- The queues of the manager itself will never come back, so a retry cannot help.

### A new task that is already active

- The old receipt handle may no longer delete the message (0021, "The code of an invalid receipt handle on AWS"), so the new one must be used. Splitting again would send every image task twice and take two places.

### The receive count of a new task

- Unlike the worker, the manager runs no native code on the content of a task, so a task that crashes every manager is not expected.

### A result that matches no image task

- The same reason as 0012: such a result can never be used, and if it is kept it returns forever. A late result is expected after a duplicate, so it is only a warning; a line that the task does not have is a bug.

## Options considered and rejected

### The threads

- One thread that receives from the two queues in turn: an empty input queue would delay every result by up to 20 seconds.
- A thread per task: the threads grow with the clients, and the results queue still needs one thread that routes them.
- A plain pool, with no sequence per task: two results of the same task could be recorded at once, and two threads could finish the same task; every task would need a lock and a flag.
- The input thread splits the file itself: a large file blocks receiving the tasks of other clients.

### Extending the task messages

- A copy adapted for the manager: two copies of the same locking and races, to explain and to fix twice.
- Extending from the receiving threads: a long poll of 20 seconds plus the work in between makes the interval up to about 40 seconds, close to the timeout of 60.

### Sending the image tasks

- `SendMessageBatch`, 10 per call: a tenth of the calls, but a new method in the shared module, and a partial failure inside a batch to handle per message. Recorded in `docs/improvements.md`.

### Failed calls

- Any failure stops the manager: one network error would lose the work of all its tasks.
- A missing response queue as a failure that will not change: one client that finished first would stop a manager that serves other clients.

### A new task that is already active

- Handle it as another task: split twice, two places.
- Delete the new copy: if the manager then crashes, the task is lost.

### The receive count of a new task

- Delete the message after 3 receives: the client would wait forever with no error.

### A result that matches no image task

- Release it, or leave it: it returns forever.

## Consequences

### The threads

- A task waits in the pool's queue when every thread of the pool is busy; its message is already received and extended.
- The results of a task wait behind the work of the same task. The results queue has a visibility timeout of 30 seconds (0007), so a result that waits longer is received again; the duplicate is harmless (0005).

### Extending the task messages

- `ExtenderTest` moves to the shared module, with one more test of a message with no limit.

### Sending the image tasks

- A file of thousands of lines takes thousands of calls.

### Failed calls

- A test proves that a missing response queue does not stop the manager.

### A new task that is already active

- The manager looks up the task ID of every new task before it splits it.

### The receive count of a new task

- Recorded in `docs/improvements.md`.

### A result that matches no image task

- A late duplicate costs one receive and one delete.
