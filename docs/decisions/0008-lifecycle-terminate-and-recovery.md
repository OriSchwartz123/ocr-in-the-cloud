# 0008 — Lifecycle, terminate and recovery

- Status: accepted

## Context

Managers start up and shut down dynamically. The `terminate` in the assignment is defined as though there is one manager (assignment p. 2). Managers can crash. In the AWS Academy environment, instances are stopped at the end of a session and restarted in the next session.

The subsections below were raised as Q4–Q9 and Q11–Q13 in the `scaling-and-lifecycle` proposal; Q10 is in 0002 ("A live manager, and a manager marked for shutdown").

### The "marked for shutdown" key, and how the manager reads it

- The decision below says the manager sees the tag "in the heartbeat check", and 0002's list of keys has no key for it. Tags in instance metadata are off by default (`docs/experiments/aws-environment-test.md`); this was an open question (Manager).

### The order of the shutdown

- The procedure below orders 3.1, 3.2 and 3.3 as the assignment does. Since `manager-core`, each task writes its summary file and sends its done message as soon as its own results are complete (0022).

### A task received during the shutdown

- The tag and no clients start the shutdown from another thread, while the input thread may be in a long poll of 20 seconds, which an interrupt does not end, and which may then return a new task.

### No clients

- The decision below says "over a sustained period", with no value. This was an open question (Parameters).

### The worker's manager, and a local worker

- The worker has only its queue URLs (0011). On a local computer its manager has no instance and no heartbeat, so a watch would delete the queues of a live manager.

### The worker's watch

- 0002 says dead after three checks with no change, with no interval; 0021 decides the worker's failures of SQS and S3, not of EC2.

### The client's safety net

- The decision below says "from time to time", with no interval (an open question, Parameters), and "subject to the cap", without saying what happens when the cap is full; at startup a full cap makes the client delete what it created and exit (0003, 0020).

### The client's marking

- 0020 decides how the `terminate` message is sent at the end whatever failed, and not after expired credentials. The marking is the second half of `terminate`.

### The cleanup script

- The decision below says "A cleanup script at the end of every session: terminates all instances with the system's tags, and deletes the system's queues and files", without saying how it is run, how the user confirms, which files, in which regions, or what it does when a step fails. There is no AWS CLI on the student's computer (0009). This was an open question (Infrastructure). Raised as Q1–Q9 in the `cleanup-script` proposal; the order of its steps and the instances launched after the preview are D3 and D5 of its design, approved by the student.
- The student's requirements for it: a preview before anything is deleted, deleted only after an explicit confirmation or an argument that confirms in advance; the machine image `ocr-base-v2` never deleted; terminate and not stop, and wait until every instance is `terminated`; both regions; at the end, what is left, and a non-zero status if anything of the system is left; run through the project's code.

## Decision

- `terminate` at the client: the client sends a `terminate` message to the shared input queue, and in addition tags all manager instances as "marked for shutdown". The manager never writes to the "marked for shutdown" tag key; the client is the only one that writes to it. Each component writes only its own tag keys, so updates do not overwrite each other. One exception: the client that launches a manager sets four of the manager's keys once, in the launch request, before the manager exists (0002, "A manager that is starting").
- Manager shutdown. There are two kinds of shutdown: because of `terminate`, and because of no clients.
  - What triggers it:
    - Shutdown because of `terminate`:
      1. "Marked for shutdown" in its tag, which the manager sees in the heartbeat check.
      2. A `terminate` message that was sent after its instance was launched. The manager deletes the message after it has started the shutdown, so that the message does not return to the queue.
    - Shutdown because of no clients:
      3. The manager has had no clients over a sustained period.
  - The procedure, the same for all three triggers:
    1. Marks "shutting-down" in its tag.
    2. Stops receiving from the shared input queue.
    3. Finishes the tasks it has already received, in the order of the assignment (assignment p. 2):
       1. Waits until all the results of the tasks it has received have arrived.
       2. Terminates its workers.
       3. Builds the summary files and sends the responses.

       In a shutdown because of no clients there are no such tasks, so steps 3.1 and 3.3 are empty.
    4. Deletes its worker queue and results queue (not the clients' response queues).
    5. Terminates itself.
  - After the shutdown: tasks that are still in the shared input queue wait there. If no live manager is left, the safety net of their clients launches a new manager. After `terminate`, a new client can also launch a new manager, as usual.
- A manager that receives a `terminate` message that was sent before its instance was launched deletes the message and ignores it. The comparison is between the send time of the message in SQS and the launch time of the instance in EC2, and both are by the AWS clock.
- Manager crash: the task message stops being extended, returns to the shared queue, and another manager takes it. Work that the dead manager has already done is lost.
- Safety net for the client: while it waits for a response, it checks from time to time that there is at least one live manager. If there is none, it launches a manager, subject to the cap.
- A worker that discovers that its manager's heartbeat is dead: deletes that manager's worker queue and results queue and terminates itself immediately, without finishing the current work. An error on deleting a queue that has already been deleted is ignored. The worker does not delete anything from S3.
- Every instance is launched so that a shutdown from inside terminates it, and does not only stop it (`instanceInitiatedShutdownBehavior`).
- A cleanup script at the end of every session: terminates all instances with the system's tags, and deletes the system's queues and files.

### The "marked for shutdown" key, and how the manager reads it

- The key is `dsp-ocr:marked-for-shutdown`, and its value is the client ID of the `terminate` (0005: the task ID). It joins the keys of 0002 ("The tags"); only the client writes it.
- In every heartbeat round, the manager reads its own instance with one `DescribeInstances` by its instance ID. If the key is there, it starts its shutdown and logs the client ID. Tags in instance metadata stay off.

### The order of the shutdown

- As written in the procedure: during a shutdown, a task whose results are complete does not write its summary file yet. When every task's results are complete, the manager terminates its workers, and only then writes the summary files and sends the done messages.

### A task received during the shutdown

- A new task that a receive returns after the shutdown has started is released at once (visibility timeout 0), not processed, and its place freed.

### No clients

- A manager on EC2 that has had no active task for 5 minutes without a break, counted from its startup or from the moment its last task ended, starts its shutdown. The check runs in the heartbeat round, beside the mark.

### The worker's manager, and a local worker

- The manager passes its own instance ID to each worker, as the worker argument `manager.instance` in user-data. The worker reads that instance by its ID.
- The worker takes `environment=ec2` or `environment=local`, default `ec2`, as the manager does (0022). With `local` it has no EC2 client and no watch, and `manager.instance` is not required.

### The worker's watch

- One thread reads the manager's instance every 30 seconds; three reads in a row with no change of the heartbeat value make the manager dead (about 90–120 seconds). The first read only sets the value.
- A manager instance that EC2 does not list, or that is `shutting-down`, `terminated`, `stopping` or `stopped`, is dead at that read.
- The status `shutting-down` in the manager's tag is not dead: the manager's heartbeat goes on during its shutdown, until it has terminated its workers.
- A failed read is logged and is not counted as a read with no change; a failure that will not change (expired credentials, a permanent access failure) stops the worker as 0021 says.
- A worker whose manager is dead exits with status 1, after the deletes of the decision above.

### The client's safety net

- What counts as live: 0002, "A live manager, and a manager marked for shutdown".
- The check runs in the waiting loop's own thread, at most once a minute: one `DescribeInstances` of the managers. If none is live, the client uploads the JARs if needed and launches a manager as at startup, with the same tags (0002, "A manager that is starting").
- A launch that cannot be made, because the cap is full or the launch failed, is logged, and the client keeps waiting; the next check tries again. Nothing is deleted.
- A failed read of the managers is a failed round of the waiting loop (0020).

### The client's marking

- After the `terminate` message, whatever its result, and never after expired credentials: one read of every manager in every state but `terminated`, and one `CreateTags` on all of them. With no manager, no call.
- If the read or the tagging fails, the client prints that the managers were not marked for shutdown and why, and exits with status 1, as for a failed `terminate` message (0020).

### The cleanup script

- How it is run: a second main class in the module `local-app`, run as `java -cp dist/local-app.jar <class> [--yes]`. It reads the region and the bucket from `config/app.properties`, and the credentials only from the standard credentials file, as the client does (0009). (Q1)
- Preview first: it lists everything of the system that it is going to terminate or delete, in both regions, and changes nothing. It deletes only when the user types exactly `yes`, or when it was started with `--yes`. Any other answer, or no console to answer from, deletes nothing, and the script exits with status 1, because the system was not cleaned. (Q2)
- The instances: every instance with the tag key `dsp-ocr:role`, in every state but `terminated` (`stopped` included), is terminated, never stopped. The script waits until every one of them is `terminated`, checking every 10 seconds, for up to 5 minutes; after that it reports the instances that are not `terminated`, with their state, and the run ends with status 1. Each check reads the instances again, so an instance launched after the preview, such as a worker that a manager launches in those seconds, is terminated too. (Q8; D5)
- The queues: every queue whose name starts with `dsp-ocr-` (0001). A queue that no longer exists when it is deleted is not a failure.
- The files: every object in the bucket of the settings, that is `tasks/`, `jars/` (Q3) and `logs/` (Q4). The bucket itself stays, empty (Q5). Every bucket whose name starts with `dsp-ocr-test-`, left by a test run, is deleted with its objects, and reported (Q6).
- Both regions, `us-east-1` and `us-west-2`, get the same treatment, whatever region the settings name. (Q7)
- The order: the instances and the wait, then the queues, then the files, then the final report. (D3)
- A step that fails: the script goes on with the other steps, and at the end reports every failure and exits with status 1. Expired credentials stop it at once (0020), since every later call would fail too. (Q9)
- The final report: the script lists again what of the system is left, in both regions, and exits with status 0 if nothing is left, otherwise 1. The empty bucket of the settings is not counted as left. A queue that SQS still lists shortly after its deletion is looked at again before it counts as left.
- It never calls an API of machine images or snapshots, so `ocr-base-v2` is never deleted by it; and it never launches, starts or stops an instance.

## Why

- Shutdown with a shared input queue: a manager that stops receiving does not lose tasks — they stay in the queue for another manager.
- Terminating the workers before building the summary files and sending the responses: after all the results have arrived the workers are no longer needed, and the summary and the sending are work of the manager alone. This way the workers do not run for nothing, and this is the order in the assignment (assignment p. 2).
- `terminate` via tags: with a shared input queue, the message reaches only one manager. Tags reach everyone without an additional queue.
- The tag alone is enough to reach all the managers. The `terminate` message to the shared input queue is kept only because the assignment defines that the client sends a termination message to the manager (assignment p. 2). Without that requirement, we would give it up, and with it the rule of send time versus launch time.
- Ignoring a `terminate` message sent before the instance was launched: after `terminate`, all the managers shut down thanks to the tag, and the message itself may remain in the shared queue; without this rule, a new manager that starts up later would shut itself down immediately.
- Recovery via SQS: this is the visibility timeout mechanism, with no need for the client to track anything.
- Safety net: tasks in the shared queue with no live manager at all, for example after `terminate` or if all the managers crashed, will not get stuck.
- A worker that terminates itself immediately: the task returns to the input queue and will be reprocessed by another manager with workers of its own, and a result sent to the queue of a dead manager would not be read.
- A worker that does not delete anything from S3: the task is reprocessed by another manager, with the same task ID and in the same folder, and the texts are overwritten by line number. Deleting would create a race with the new manager, and could delete the input file or texts that it has already written.
- Termination and not stopping, and a cleanup script: according to the Learner Lab Readme, instances that were stopped are restarted automatically in the next session, without the software on them necessarily running. Verified in the experiment: user-data runs only on the first launch of an instance, so an instance that the environment restarts in the next session comes up without its software running (`docs/experiments/aws-environment-test.md`).

### The "marked for shutdown" key, and how the manager reads it

- `DescribeInstances`: no change to the launch request, and the same code that reads tags everywhere else. The cost is one more EC2 call per manager every 30 seconds.
- The client ID as the value: the manager's log names who asked for the shutdown.

### The order of the shutdown

- It is the order of the assignment (assignment p. 2), and the reason of the procedure above: the workers do not run for nothing while the manager builds and sends.

### A task received during the shutdown

- "Stops receiving" holds, and in a shutdown because of no clients there are indeed no tasks. The task is not lost: another manager, or its client's safety net, takes it.

### No clients

- 5 minutes covers a user who runs several clients one after another, at the price of 5 minutes of an idle manager and its margin worker (0003).
- The heartbeat round already owns the manager's tags and runs every 30 seconds, so the triggers that the manager finds by itself are in one place.

### The worker's manager, and a local worker

- The instance ID: one call by ID, and a `terminated` instance is seen at once.
- `environment`: one meaning per argument, as 0022 decided for the manager; a local run is said explicitly.

### The worker's watch

- 30 seconds: the interval of the heartbeat, so three checks are about three heartbeats.
- An instance that has ended will never write a heartbeat again, so waiting two more reads only delays the end.
- A failed read is not a miss: otherwise an EC2 outage of 90 seconds would make every worker delete a live manager's queues, which stops that manager (0022).
- Status 1: the process ended because something it needs is gone, as for a missing queue (0021).

### The client's safety net

- Once a minute: one call per client per minute, while a dead manager is found within about a minute after its heartbeat is too old; no second thread, and the failure policy of the waiting loop (0020) covers the check.
- Keep waiting after a launch that cannot be made: the task is already in the shared input queue, and a slot frees up when another manager ends. 0008 already accepts that a client may wait long (no fixed timeout).

### The client's marking

- Every manager but `terminated`: a `pending` manager would otherwise miss the mark and run until it has no clients.
- A failed marking is reported: the user must learn that the managers will not stop.

### The cleanup script

- A main class in `local-app`: no new module and no change to the assignment's command line; the same JAR, settings file and credentials as the client.
- `yes` in full: a stray Enter or `y` does not delete the shared input queue. Status 1 after a refusal: the system was not cleaned, and the status says so.
- `jars/`: 0006 says the script deletes whatever remains; the client uploads the JARs again before it launches a manager (0009), and between versions (0012) there is no doubt which version is in S3.
- `logs/`: 0024 says the script deletes it. Whoever needs a log downloads it before the cleanup.
- The bucket stays: 0006 speaks of what remains in the bucket, not of the bucket; and the name of a bucket is not always available at once to be created again after it is deleted.
- Test buckets: one tool removes every leftover of the system and of its tests; the report names them, so the user learns that a test left something.
- The other region: an instance of the system there is a fault, and it costs money.
- 5 minutes: the value of `Ec2TestRun`, which was enough in every run on EC2 (`docs/experiments/ec2-lifecycle.md`).
- Going on after a failed step: the most is removed in one run, and the final report shows what is truly left.
- The order: only after every instance is `terminated` can nothing of the system write again, so the queues and the files that are deleted after that stay deleted.
- Reading the instances again in every check: the decision above terminates all instances with the system's tags, and an instance launched after the preview would otherwise be left.

## Options considered and rejected

- A "system-wide shutdown" that blocks launching new managers: will be documented as a possible improvement.
- A control queue per manager for passing `terminate`: one mechanism and a real message to each manager, and no need for the launch time rule; rejected because it adds a queue per manager, and the current design already works.
- Several `terminate` messages to the shared input queue, one per active manager: the queue does not direct a message to a specific manager; one manager can receive two and another none, and a full manager does not receive at all.
- `terminate` only via tags: the assignment describes a message to the manager (assignment p. 2).
- A fixed timeout at the client: a large file can take a legitimate amount of time.
- Code that cleans up at the moment of a crash: does not run in hard failures, such as an instance that was stopped or a process that was killed.
- A Reset of the lab: deletes everything and does not restore the budget.

### The "marked for shutdown" key, and how the manager reads it

- Tags in instance metadata, read through the metadata service: no EC2 call, but a change to the launch request and a second way to read tags.
- The value `true`: the log cannot name who asked.

### The order of the shutdown

- Each task ends as soon as its results are complete, and the workers are terminated when the last result of the last task arrives: no client waits for another, but the order differs from the assignment for the tasks that complete earlier.

### A task received during the shutdown

- Keeping it and finishing it: served at once, but a shutdown because of no clients could then have a task, and the shutdown grows.

### No clients

- 2 minutes: a client that starts a moment later launches a new manager, 1–2 minutes of boot.
- 10 minutes: an idle manager costs longer, and the tests wait longer.
- The check in the scaling thread: two threads of the manager would start a shutdown on EC2. A thread of its own: one more thread for a check of microseconds.

### The worker's manager, and a local worker

- The manager ID as the argument, with a read by the tags: works, but needs two filters, and an ended instance is not seen as quickly.
- The manager ID taken from the name of the worker queue: no argument, but meaning parsed out of a name.
- The watch only when the argument is given, with no `environment`: one argument with two meanings, which 0022 rejected for the manager.

### The worker's watch

- 60 seconds: half the calls, but dead only after 3–4 minutes, while results go to a dead manager's queue.
- An ended instance as one more read with no change: two more reads of waiting for nothing.
- A failed read as a read with no change: see Why.
- Status 0: whoever reads the log would see a normal end.

### The client's safety net

- Every round of the waiting loop (about 20 seconds): three times the calls, against the EC2 rate limit of 0002's consequences.
- Every 2 minutes: a task waits longer before its manager is replaced.
- A thread of its own: a second thread in the client, and the failure policy applied twice.
- Report and exit when the launch cannot be made, as at startup: the task stays in the queue with no client to read its done message.

### The client's marking

- Tagging only `running` managers: see Why.
- A failure only logged, with the status unchanged: the user does not learn that the managers will not stop.

### The cleanup script

- A fifth module with its own `cleanup.jar`: changes the four modules of 0009 and two requirements of `build-and-packaging`, and adds a JAR of about 45 MB. A word in the client's own command line (`local-app.jar cleanup`): changes the assignment's command line. A Maven profile: needs the source and a build to clean up, and surefire has no console for the confirmation.
- `y` or `yes`, in any case: too easy to confirm by mistake. A status of its own for a refusal: not needed; the system was not cleaned, as in any other run that leaves something.
- Keeping `jars/`: the next run starts faster, but something of the system stays in S3.
- Downloading `logs/` to a local folder before deleting it: more code, for logs that can be downloaded by hand. Keeping `logs/`: contradicts 0024.
- Deleting the bucket: its name may not be available at once when the next client creates it again.
- Leaving the test buckets to `-Paws-leftovers` and the console: a second tool for the same kind of leftover.
- Only reporting the other region: an instance there costs money until it is removed by hand.
- 10 minutes, or no limit: a stuck instance makes the user wait longer, or for ever, before learning of it.
- Stopping at the first failed step: one failure leaves everything after it. Skipping the files when an instance is not `terminated`: one more rule; the final report already shows a file written again.
- Deleting the queues first, so that the managers and the workers stop by themselves (0021, 0022): indirect and slower, and a `stopped` instance never runs to see it. All the steps at once: a running worker would upload into a folder that was just deleted.
- Terminating only the instances of the preview: a worker launched in those seconds is left.

## Consequences

- After `terminate`, a new client can launch a new manager.
- Tasks of a manager that crashed are processed from the beginning, that is, there is work that is lost.
- The client's safety net and the heartbeat check at the workers add calls to EC2.
- The cleanup script must be remembered and run at the end of every session.

### The "marked for shutdown" key, and how the manager reads it

- One more EC2 call per manager every 30 seconds.
- A tag update is not immediately visible (0002), so a manager may run one or two more rounds before it sees its mark.

### The order of the shutdown

- During a shutdown, a task has one more state, "results complete", and the client of a task that completed early waits for the others.

### A task received during the shutdown

- Such a task waits for another manager, or for its client's safety net.

### No clients

- Measured in rounds of 30 seconds, so the shutdown starts between 5 and 5.5 minutes. A manager on a local computer never shuts down with no clients, since it has no heartbeat round (0022).
- A client that read the tags just before the shutdown may send its task to this manager; it stays in the queue, and its safety net launches a manager.

### The worker's manager, and a local worker

- The worker has two more arguments, in the `system-settings` spec; the manager's user-data for a worker passes `manager.instance` and never `environment`.

### The worker's watch

- One more thread in the worker, and one `DescribeInstances` per worker every 30 seconds.
- If EC2 can be read but the manager's heartbeat cannot be written, the workers delete a live manager's queues; the manager stops on a missing queue (0022), and its tasks are processed again by another manager. Correctness holds, and the work is redone.

### The client's safety net

- One `DescribeInstances` per waiting client per minute.
- A client may wait while the system is full; it keeps trying every minute.

### The client's marking

- One `DescribeInstances` and one `CreateTags` per client run with `terminate`.

### The cleanup script

- SQS refuses to create a queue with the name of a queue deleted in the last 60 seconds, so a client started within a minute after the script fails at startup on the shared input queue. The README's "How to run" says to wait a minute.
- The next client run uploads both JARs again, about 107 MB, before it launches a manager.
- A log that was not downloaded before the cleanup is lost.
- An empty bucket of the system stays in the account; the final report does not count it.
- After a failed termination the files are still deleted, and an instance that is still running may write some again; the final report shows them, with status 1, and a second run removes them.
- `local-app.jar` has a second entry point besides the client.
