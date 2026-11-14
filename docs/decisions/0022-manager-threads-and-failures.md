# 0022 — The manager's threads and failures

- Status: accepted

## Context

0001 decides the manager's queues, 0007 the order of its steps and the extension of its task messages every 20 seconds, 0008 its shutdown, and 0012 what it does with a message that fails to decode. They do not decide how the manager's work is split between threads, how the extension is run, how the image tasks are sent, or what the manager does when its own call to SQS or S3 fails (0020 is the client's policy, 0021 the worker's). Raised as Q1, Q8, Q9, Q10, Q11 and Q13 in the `manager-core` proposal.

### The threads

- The manager receives from two queues, each with long polling of 20 seconds (0007), and must handle several clients in parallel (assignment p. 2). The work of a task (splitting the input file, sending the image tasks, recording the results, the summary file and the done message) can take long for a large file. If two threads could work on the same task, the last two results of a task could arrive together, both threads would see that every line has a result, and two summary files and two done messages would be sent. Q1, and the size of the pool, Q1.1.

### Extending the task messages

- The worker's extender (0021) is one scheduler thread with a registry that is safe for concurrent use, a catch of everything in each round, a receipt handle error as a harmless race, and a limit of 5 minutes per message. It was written for the worker only. Q8.

### Sending the image tasks

- The manager sends one image task per line (0005). SQS also has a call that sends 10 messages at once. Q13.

### Failed calls

- The SDK already makes three attempts in total (0020). After that the exception reaches the manager. Some queues belong to the manager (its worker queue and results queue), one is shared by every manager and deleted only by the cleanup script (the shared input queue, 0001), and the response queue belongs to a client, which deletes it after its first done message (0001). Q9 and Q9.4.

### A new task that is already active

- A task message whose extension failed, or came late, becomes visible again, and the same manager can receive it while the task is still active. Q10.1.

### The receive count of a new task

- The worker ends an image task after 3 receives (0007), because an image can crash the process. Q10.2.

### A result that matches no image task

- A result can arrive for a task that is no longer active in the manager (a late duplicate after the done message, or a task that was given up), or with a line number that its task does not have (a bug). Q11.

### The launch time

- 0008 compares the send time of a `terminate` message in SQS with the launch time of the manager's instance in EC2, both by the AWS clock. On a local computer there is no instance. Q6.

### An input file that cannot be read

- The key of the input file may not exist (the client deleted its folder after a done message of another manager, 0001; the cleanup script ran; a bug), or the read may fail after the SDK's retries. Before this decision the protocol had no way to tell a client that its task failed (0005), so the client of such a task would wait forever. Q14.

### The source of the launch time on EC2

- "The launch time" below leaves to `ec2-deployment` which call gives the launch time of the instance. The manager also needs its own instance ID, to tag itself (0002). Instances come with `IMDSv2: Required` (`docs/experiments/aws-environment-test.md`). Raised as Q1 in the `ec2-deployment` proposal.

### The manager on a local computer

- The manager has run on a local computer with `credentials=profile` (`worker-loop`, `manager-core`, `local-integration`). There it has no instance to tag, no instance ID and no launch time of an instance. From `ec2-deployment` on, the client launches a manager whenever none is available, and the client's command line is fixed by the assignment (assignment p. 3). Raised as Q19 in the `ec2-deployment` proposal.

## Decision

### The threads

- The input thread and the results thread only receive. Each hands what it received to a pool of threads, keyed by the task ID: the approach of the `ActorThreadPool` of the Reactor pattern, in which the actor is the task ID.
- The work of one task runs in sequence, in the order it was handed over; the work of different tasks runs in parallel. The work handed over: splitting the input file and sending the image tasks; recording a result; and, when every line has a result, writing the summary file and sending the done message.
- The sequence is kept by a map from task ID to that task's queue of jobs, and a set of the tasks that have a job running, both changed under one lock. A task gets a run in the pool only when it is not in the set, and leaves the set only when its queue is empty; each run executes one job and then hands the pool the next run of the same task.
- The size of the pool: min(manager-clients-n, 4) threads.
- The split of a file is handed over in jobs of 50 links: a job sends the image tasks of up to 50 links, then hands the next job of the same task to the pool.
- A `terminate` message has no task ID, and is handled by the input thread itself (0008).
- One scheduler thread extends the task messages ("Extending the task messages" below). The heartbeat thread (0002) and the periodic check (0003) are added in later changes.

### Extending the task messages

- The worker's extender moves to the shared module and becomes general: a description string instead of an image task, an optional limit per message (the worker keeps 5 minutes, the manager has none), and interfaces for the log and for the reaction to a failure that will not change. The worker's behavior and its tests do not change, and they pass.

### Sending the image tasks

- One `SendMessage` per line, with the existing method of the shared module.

### Failed calls

- The rule of 0021: a failed call that may succeed later is logged, and the manager goes on; a failure that will not change stops the manager: every thread stops, one message names the reason, and the process exits with status 1. The task messages in hand return by their visibility timeout to another manager (0008).
- The failures that will not change: the manager's worker queue, its results queue, or the shared input queue does not exist; expired credentials; a permanent access failure (0020).
- A response queue that does not exist is not a failure that will not change: when the done message cannot be sent because of it, the manager ignores the error, deletes the task folder, deletes the task message and goes on (0001, 0006).
- An error of a receipt handle is never a failure that will not change (0021).
- By call:
  - A failed call during startup (creating the queues): exit with status 1, since no task is in hand yet.
  - A failed receive: wait 20 seconds and receive again.
  - Sending an image task fails: the task is given up: its message is no longer extended and is released, so that it is split again, and its place is freed.
  - Writing the summary file or sending the done message fails: the results are kept, the task message is still extended, and the step is tried again 20 seconds later.
  - Deleting a result fails: logged; the result returns as a harmless duplicate (0005).
  - Deleting the task message after the done message fails: logged; a second done message is handled by 0001 and 0006.
  - Reading the input file: "An input file that cannot be read" below.

### A new task that is already active

- The manager keeps the task, uses the receipt handle of the new receive from then on, and does not split it again or take another place.

### The receive count of a new task

- The manager does not check the receive count of a new task whose input file it can read. It checks it only when the read fails ("An input file that cannot be read" below).

### A result that matches no image task

- A result of a task that is not active is logged as a warning and deleted. A result with a line number that its task does not have is logged as an error and deleted. Neither changes any task.

### The launch time

- The manager gets its launch time from a source behind one interface.
- In `manager-core` the source is the moment the manager process started, by the computer's clock.
- In `ec2-deployment` the source becomes the launch time of the manager's instance, by the AWS clock, as 0008 names it. The rule of 0008 does not change.
- A `terminate` message sent at the launch time itself counts as sent after it.

### An input file that cannot be read

- The key does not exist: the task ends at once with a done message that carries the error `input file not found: <bucket>/<key>` and no summary file (0005, "A task that could not be processed").
- The read fails with a failure that may succeed later: the task message is released, and its place is freed. When the receive count of the task message is greater than 3, the task ends with a done message that carries `input file could not be read after 3 attempts: <exception class>`, as the worker does with an image (0007).
- The read fails with a failure that will not change: the manager stops ("Failed calls" above).
- If the response queue no longer exists when this done message is sent, the manager deletes the task folder and the task message, as for any done message (0001, 0006).

### The source of the launch time on EC2

- The manager gets its instance ID from the instance metadata service, through the SDK's `Ec2MetadataClient` (the artifact `imds`, 0009), and its launch time from `LaunchTime` of `DescribeInstances` for that ID. Both are read once, at startup.
- `LaunchTime` has a precision of one second, while the send time of a message has milliseconds. With "a message sent at the launch time itself counts as sent after it", a `terminate` sent up to one second before the launch can count as sent after it. This is accepted.

### The manager on a local computer

- The manager takes a separate argument, `environment=ec2` or `environment=local`, at most once, with `ec2` the default, so that user-data does not pass it. With `environment=local`, the manager writes no tags, runs no heartbeat thread and no scaling, and its launch time is the start of its process.
- The client has no such switch: from `ec2-deployment` on, it always works with EC2.

## Why

### The threads

- Receiving only: a long poll, or a large file, of one task never stops the manager from receiving the tasks and the results of other clients (assignment p. 2).
- One task in sequence: only one thread at a time sees the state of a task, so exactly one thread sees that every line has a result, and exactly one summary file and one done message are sent. The lock passed between two jobs makes everything the first wrote visible to the second, so no lock is needed on the state of a task.
- Different tasks in parallel: a large file of one client does not delay the others.
- A pool and not a thread per task: the number of threads does not grow with the number of clients.
- min(manager-clients-n, 4): at most manager-clients-n tasks are active, so more threads would never all have work; the work waits on the network, not the CPU, so 4 threads let 4 tasks advance on an instance of 2 vCPUs; 4 stays far below the 50 connections of the SDK's HTTP client, which the receiving threads and the extender also use; and a large manager-clients-n from a client does not create a large number of threads.
- Jobs of 50 links: the results of the same task, and the jobs of other tasks, run between two jobs. Otherwise the results of a large file would wait until its whole split has ended, longer than the 30 seconds of the results queue (0007), and be received again.

### Extending the task messages

- One implementation of the subtlest code in the project: the locking, the races and the catch, already tested on AWS in `worker-loop`.
- No limit for the manager: a large task can legitimately take long, as 0008 says of a fixed timeout at the client; SQS stops it after 12 hours (0001).

### Sending the image tasks

- No new code in the shared module, and each failure is about one message. The time it takes no longer blocks receiving, since it runs in the pool.

### Failed calls

- One rule for the two components that run on EC2.
- A missing response queue is expected: a task can reach two managers, and the client deletes its response queue after the first done message (0001).
- The queues of the manager itself will never come back. The shared input queue is deleted only by the cleanup script, at the end of a session (0001, 0008), so it will not come back either, and every receive would fail.

### A new task that is already active

- The old receipt handle may no longer delete the message (0021, "The code of an invalid receipt handle on AWS"), so the new one must be used. Splitting again would send every image task twice and take two places.

### The receive count of a new task

- Unlike the worker, the manager runs no native code on the content of a task, so a task that crashes every manager is not expected. A read that keeps failing is the one case that would otherwise never end.

### A result that matches no image task

- The same reason as 0012: such a result can never be used, and if it is kept it returns forever. A late result is expected after a duplicate, so it is only a warning; a line that the task does not have is a bug.

### The launch time

- One interface: the rule and its tests are the same on a local computer and on EC2; only the source changes.
- The start of the process, locally: no argument, no call to AWS, no new message type; the rule runs and is tested locally.
- The instance's launch time on EC2: exactly what 0008 names. A `terminate` sent while the instance boots is judged as sent after the launch, as 0008 requires.

### An input file that cannot be read

- The client knows at once that its task failed, and why, instead of waiting forever.
- A missing key will not appear later, so there is nothing to wait for. A failed read may succeed later, so it gets another chance, and the receive count makes sure the task still ends.

### The source of the launch time on EC2

- `LaunchTime` is exactly the value 0008 names, "the launch time of the instance in EC2", by the AWS clock. The manager needs an EC2 client anyway, to tag itself and to launch workers.
- The instance ID from the metadata service: no call to EC2 and no change to user-data.
- The precision of one second is accepted because the tags shut every manager down anyway after `terminate` (0008); the message is kept only because the assignment requires it.

### The manager on a local computer

- One meaning per argument: `credentials` keeps choosing only the source of the credentials (0009), and a local run is said explicitly, not guessed.
- `ec2` as the default: as with `credentials=instance`, the cloud needs nothing extra, and nothing in user-data can select a local run by mistake.
- No switch in the client: its command line is the assignment's, and the examiner never runs it without EC2.

## Options considered and rejected

### The threads

- One thread that receives from the two queues in turn: an empty input queue would delay every result by up to 20 seconds.
- A thread per task: the threads grow with the clients, and the results queue still needs one thread that routes them.
- A plain pool, with no sequence per task: two results of the same task could be recorded at once, and two threads could finish the same task; every task would need a lock and a flag.
- The input thread splits the file itself: a large file blocks receiving the tasks of other clients.
- A pool of manager-clients-n threads: the number of threads is set by a client's argument, with no bound.
- A constant 2 threads, the vCPUs of the likely instance types: the work waits on the network, so the CPU would be idle while tasks wait.
- The whole split of a file in one job: the results of a large file are received again while they wait.

### Extending the task messages

- A copy adapted for the manager: two copies of the same locking and races, to explain and to fix twice.
- Extending from the receiving threads: a long poll of 20 seconds plus the work in between makes the interval up to about 40 seconds, close to the timeout of 60.

### Sending the image tasks

- `SendMessageBatch`, 10 per call: a tenth of the calls, but a new method in the shared module, and a partial failure inside a batch to handle per message. Recorded in `docs/improvements.md`.

### Failed calls

- Any failure stops the manager: one network error would lose the work of all its tasks.
- A missing response queue as a failure that will not change: one client that finished first would stop a manager that serves other clients.
- A missing shared input queue that does not stop the manager: it would log an error every 20 seconds, forever, until it is terminated.
- Creating the shared input queue again: a queue that the cleanup script deleted on purpose would come back.

### A new task that is already active

- Handle it as another task: split twice, two places.
- Delete the new copy: if the manager then crashes, the task is lost.

### The receive count of a new task

- Delete the message after 3 receives in every case: the client would wait forever with no error.

### A result that matches no image task

- Release it, or leave it: it returns forever.

### The launch time

- A message that the manager sends to its own results queue at startup, whose `SentTimestamp` is the launch time: the same clock as the send time, but the message has no type (the one receive method would delete it, 0012), so it would need a new message type or a second receive method; and on EC2 it is sent only after the instance has booted, so a `terminate` sent meanwhile would be ignored, against 0008.
- An argument `launch.time` given by hand: a manual argument, and a mistake in it reverses the rule.
- No rule on a local computer: a `terminate` left in the queue by an earlier local run would shut a new manager down at once.

### An input file that cannot be read

- A new message type `task-failed`: the done message stays as it is, but there would be one more type, and the client would wait for two.
- A summary file with one error line: no change to the protocol, but the output looks like a normal run with one failed image, and the client exits with status 0.
- Log and delete, and send nothing: the client waits forever.
- Any failed read ends the task at once: a short S3 failure ends a task that could have succeeded.
- A failed read released with no limit: a read that always fails is never answered.

### The source of the launch time on EC2

- Both values from the instance identity document (`instanceId`, `pendingTime`): no call to EC2, but not the value that 0008 names.
- The instance ID read with `curl` in user-data and passed as an argument: no `imds` artifact, but more bash in user-data, and one more argument.
- Deciding after a check that logs both values on one instance: the check would not change what 0008 names.

### The manager on a local computer

- `credentials=profile` also meaning "not on EC2": no new argument, but one argument with two meanings.
- Asking the metadata service, and running locally when there is none: no argument, but a wait of a few seconds at every local startup (0009, "Consequences"), and a local run that silently behaves differently.
- A switch in the client for a local run (a setting or an environment variable): `local-integration` could be repeated, at the cost of a switch in the product that the examiner never uses.

## Consequences

### The threads

- A task waits in the pool's queue when every thread of the pool is busy; its message is already received and extended.
- A result that still waits in the pool longer than 30 seconds is received again; the duplicate is harmless (0005).
- Every job runs inside a catch of every error, and the hand-over of the next job is in a `finally`; otherwise an error would be kept unseen in the job's `Future`, and its task would never get another job.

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

### The launch time

- On a local computer two clocks are compared: SQS's for the send time and the computer's for the launch time. A `terminate` sent within their difference of the startup may be judged wrongly; the local tests leave a few seconds between the two.
- `ec2-deployment` replaces the source (`docs/roadmap.md`, item 9).

### An input file that cannot be read

- The done message has an optional error (0005), and the client handles it (0020, "A done message with an error").

### The source of the launch time on EC2

- One call to EC2 at startup, and a dependency on the metadata service; on a local computer neither is used ("The manager on a local computer").

### The manager on a local computer

- The manager has one more argument, in the `system-settings` spec.
- A client cannot see a manager that runs locally, since it has no tags, so a local manager and a client together make the client launch a manager on EC2. `local-integration` is not repeated as it was.
