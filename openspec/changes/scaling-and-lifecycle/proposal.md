# Proposal

## Why

The system launches managers and workers on EC2, but nothing ever shuts them down except the end of a process: a manager never scales its workers down, never shuts down when it has no clients, never reads the "marked for shutdown" tag (the client never writes it), and never terminates its workers; a worker never notices that its manager died; and a client whose task is in the shared input queue with no live manager waits forever. This is item 10 of `docs/roadmap.md`, with everything that `ec2-deployment` moved into it.

## What Changes

- **Scale-down with hysteresis (0003).** The scaling thread also shuts down one worker when, over a sustained period, the manager has more workers than its target, keeping a margin of 1: after 3 rounds in a row that are over, it terminates one worker, a `stopped` one first, otherwise the last launched; a `shutting-down` worker is left out of k only for this decision, and still holds its slot against the cap (0003, "Scale-down"; Q1, Q2, Q15).
- **`terminate` by tag (0008).** A client run with `terminate` sends the `terminate` message, as it does today, and then tags every manager instance as "marked for shutdown". The key is `dsp-ocr:marked-for-shutdown`, with the client ID as its value; the manager reads it by `DescribeInstances` of its own instance in its heartbeat round; a failure of the tagging is reported with status 1 (0008; Q4, Q13).
- **The manager's shutdown procedure (0008),** one procedure for its three triggers (the tag, a `terminate` message sent after its launch, no clients): marks `shutting-down` in its tag, stops receiving, waits for all the results of the tasks it has, terminates its workers, builds the summary files and sends the done messages, deletes its two queues, and exits, so that user-data keeps its log and terminates the instance (0024). Today only the `terminate` message triggers a shutdown, and it neither writes the tag nor terminates the workers. The order is the assignment's, as 0008 is written: a task that completes during the shutdown waits for the others, and its done message is sent only after the workers are terminated (Q5); a task received after the shutdown started is released at once (Q6).
- **Shutdown with no clients (0008):** a manager with no active task over a sustained period shuts down by the same procedure, after 5 minutes, checked in the heartbeat round (0008; Q7).
- **The worker's watch on its manager's heartbeat (0002, 0008):** by a change of the value, dead after three checks with no change; then the worker deletes its manager's worker queue and results queue, nothing in S3, and exits at once, so that user-data terminates it. The worker gets its manager's instance ID as `manager.instance`, and takes `environment=ec2|local` as the manager does; it reads every 30 seconds; an instance that has ended is dead at once; a failed read is not a miss; it exits with status 1 (0008; Q8, Q9).
- **The client's safety net (0008):** while it waits for its done message, the client checks from time to time that a live manager exists, and if none does, launches one under the cap. Live: running, `active` or `starting`, a live heartbeat and not marked, whatever its capacity, and a marked manager is not available either (0002; Q10); once a minute, in the waiting loop (Q11); a launch that cannot be made is logged and the client keeps waiting (0008; Q12).
- **The log of an instance that is terminated from outside:** user-data uploads it every 30 seconds while the process runs (0024; Q3).
- **Recovery from a manager crash (0008)** needs no new mechanism: its task messages return by their visibility timeout (already built), its workers end by the watch above, and the safety net launches a manager if none is left. This change tests it on EC2.

### Safety rules of this change (given by the student, no exceptions)

1. Never more than 19 instances; in tests, at most 4 instances at any moment.
2. Every instance that a test launches gets a tag unique to the run (`dsp-ocr:test-run`, P1 of `ec2-deployment`; its workers are found by the manager ID), and is terminated, never stopped, also when the test fails.
3. At the end of every run, a leftovers check that no instance of the run is in any state but `terminated`, in both regions (`us-east-1` and `us-west-2`).
4. Before every task that launches an instance, apply stops and waits for the student's approval. These tasks are marked **[AWS] [EC2]** in `tasks.md`.

Shutdown from inside stays set to terminate (0008), as in `ec2-deployment`.

## Decisions and answers

- Implements: 0002 (the workers' check of the heartbeat by change), 0003 (scale-down with hysteresis), 0008 (all of it except the cleanup script), with 0020, 0021, 0022 and 0024 for the failures and the end of a process.
- Closes in `docs/open-questions.md` (removed there, task 0.1): "The hysteresis values — threshold, time and margin.", "How long a manager stays with no clients before it shuts down.", "How often the client's safety net checks." (Parameters); "Turn on 'Allow tags in instance metadata'…" and the log of an instance terminated from outside (Manager).
- The student's answers, on 2026-11-15:
  - Q1–Q13: (a) or the recommended combination of each, as below. Recorded in 0003, "Scale-down" (Q1, Q2); 0024, "The log while the process runs" (Q3); 0008, its new subsections (Q4–Q9, Q11–Q13); 0002, "A live manager, and a manager marked for shutdown" (Q10), with the student's reason: the safety net handles the case in which there is no live manager at all, and a live manager that is full will free up in the end.
  - Q14: (a), a process decision, recorded as P1 below.
  - Q15: (a), narrowed by the student: a `shutting-down` worker is left out of k only in the decision whether to scale down; it is still counted in the scale-up's k and against the global instance cap (free slots), because the instance still exists, and otherwise the manager could launch a new worker into a slot that has not been freed yet (0003, "Which instance states are counted"). Only `shutting-down` is left out; a `stopping` worker is still counted. With a test of its own. Recorded in 0003, "Scale-down".
- Nothing is open in this change. The questions are kept below as they were asked, with their options.

### P1. The tests on EC2 (Q14)

- Context: at most 4 instances at any moment (rule 1), and `Ec2TestRun.MAX_INSTANCES_IN_A_TEST` was 2.
- Decision: four tests, E1–E4 as in Q14 (a), each its own **[AWS] [EC2]** task; `MAX_INSTANCES_IN_A_TEST` = 4; a global instance cap of 4, and 5 in E4, where the test sends its own task with no client, so that only one manager, with at most 2 workers, can run.
- Why: every feature of the change is seen on EC2 with four launches, and E3 covers the crash, the worker's watch and the safety net together.
- Options considered and rejected: a test per feature (about 7 launches, the same coverage); only E2 and E3 (the tag alone, the scale-down and no clients not seen on EC2).
- Consequences: E3 reaches 4 instances, held there by the cap of 4; E4 waits about 5 minutes for the no-clients shutdown.

### Q1. The hysteresis values (0003; Parameters)

- Context: 0003 says "when, over a sustained period, more workers are running than required, shut down one worker, and leave a small margin". The scaling round runs every 30 seconds. Proposed reading: a round is "over" when k − target > margin; after T consecutive rounds that are over, one worker is shut down and the count starts again. So "threshold" and "margin" are one value. With no message in the worker queue, target is 0, and the manager keeps `margin` workers until it shuts down with no clients (Q7).
- (a) Margin 1, T = 3 rounds (about 90 seconds). Pros: a burst of new tasks finds a warm worker; 90 seconds is longer than one gap between two tasks of a client. Cons: an idle manager keeps one worker until its no-clients shutdown.
- (b) Margin 0, T = 4 rounds (2 minutes). Pros: no idle worker at all. Cons: a new task right after the scale-down waits for a worker to boot (about 1–2 minutes).
- (c) Margin 1, T = 10 rounds (5 minutes). Pros: almost never shuts down and relaunches. Cons: pays for idle workers longer.
- Recommended: (a).

### Q2. How a worker is shut down on scale-down, and which one (0003)

- Context: 0003 says "shut down one worker", not how. A worker may be in the middle of an image.
- (a) The manager calls `TerminateInstances` on one worker: a `stopped` one first (it does no work, 0003), otherwise the one launched last. Its images in flight return by their visibility timeout (60 seconds) and are processed again; a duplicate result is harmless (0005). Pros: one call, no new mechanism, works for a stuck worker. Cons: the work in flight is redone; its log is lost unless Q3 says otherwise.
- (b) A graceful stop: the manager writes a tag on the worker (a new key), the worker reads its own tag in its watch round (Q9), finishes its images and exits, and user-data keeps its log and terminates it. Pros: no lost work, the log is kept. Cons: a new key and a new path in the worker; a stuck worker never stops, so a fallback to (a) is still needed.
- Recommended: (a).

### Q3. The log of an instance terminated from outside (Manager)

- Context: `TerminateInstances` does not let user-data run its last commands, so the log is not uploaded (found in `ec2-deployment`, task 8.2). This change adds three such terminations: scale-down, the workers at the manager's shutdown, and the tests.
- (a) user-data also uploads the log every 30 seconds in the background while the process runs, to the same key `logs/<role>-<instance ID>.log`; the final upload after the exit overwrites it. Pros: a terminated instance leaves its log up to its last 30 seconds; the measurement test already does this. Cons: one more S3 `PUT` per instance every 30 seconds (about $0.0006 an hour per instance at the public price); more bash in user-data.
- (b) Accept the loss: the instances terminated from outside are healthy workers, whose log matters less. Pros: nothing to build. Cons: a worker that misbehaved before a scale-down leaves no trace.
- (c) The graceful stop of Q2 (b), also at the manager's shutdown. Pros: the full log. Cons: as in Q2 (b), and a test or the cleanup script still loses the log.
- Recommended: (a).

### Q4. How the manager reads "marked for shutdown", and the key (0008; Manager)

- Context: 0008 says the manager sees the tag "in the heartbeat check", and the client is the only one that writes the key; 0002's list of keys has no key for it. Tags in instance metadata are off by default (`docs/experiments/aws-environment-test.md`).
- (a) In each heartbeat round, one `DescribeInstances` of its own instance ID. Pros: no change to the launch request; the same `Instances` code as everywhere. Cons: one more EC2 call per manager every 30 seconds.
- (b) The client's launch request turns on tags in instance metadata (`MetadataOptions`), and the manager reads the key through `Ec2MetadataClient`. Pros: no EC2 call. Cons: a change to the launch request, and a second way to read tags.
- The key: (i) `dsp-ocr:marked-for-shutdown`, with the client ID of the `terminate` as its value (0005: the client ID is the task ID), so the manager's log can name who asked; (ii) the same key with the value `true`.
- Recommended: (a) with (i).

### Q5. The order of the shutdown steps against the per-task flow (0008) — may need a change of 0008

- Context: 0008 orders the shutdown as the assignment does: 3.1 wait until all the results of the received tasks have arrived, 3.2 terminate the workers, 3.3 build the summary files and send the responses. Today each task writes its summary file and sends its done message as soon as its own results are complete (0022, `manager-core`).
- (a) As written: during a shutdown, a task whose results are complete does not write its summary file yet; when every task's results are complete, the manager terminates its workers and then hands every task the job that writes its summary file and sends its done message. Pros: exactly 0008 and the assignment. Cons: the client of a task that completed early waits for the others; one more state of a task.
- (b) Each task ends as today; the workers are terminated when the last result of the last task arrives, before that task's summary file. Pros: no client waits for another. Cons: the order differs from 0008 for the tasks that complete earlier; 0008 must be changed and its reason rewritten.
- Recommended: (a), because 0008 is final and follows the assignment.

### Q6. A new task received after the shutdown has started (0008)

- Context: the tag and the no-clients triggers start the shutdown from another thread, while the input thread may be in a long poll of 20 seconds, which an interrupt does not end. It may return a new task after the shutdown has started.
- (a) The input thread releases it at once (visibility timeout 0), so that another manager receives it, and frees its place. Pros: "stops receiving" holds; in a no-clients shutdown there are no tasks, as 0008 says. Cons: the task waits for another manager, or for a client's safety net.
- (b) The manager keeps it and finishes it as a task it has received. Pros: the task is served at once. Cons: a no-clients shutdown may then have a task; the shutdown is longer.
- Recommended: (a).

### Q7. How long a manager stays with no clients (0008; Parameters)

- Context: "no clients" means no active task. The clock starts when the number of active tasks becomes 0, and at startup. The check runs in the heartbeat round, beside the tag (proposed in design D4).
- (a) 2 minutes. Pros: cheap. Cons: a client that starts a moment later launches a new manager (1–2 minutes of boot).
- (b) 5 minutes. Pros: covers a user who runs several clients one after another. Cons: an idle manager (and its margin worker, Q1) costs 5 minutes.
- (c) 10 minutes. Cons: an idle manager costs longer; the tests wait longer.
- Recommended: (b).

### Q8. How a worker knows its manager, and a local run (0002, 0008)

- Context: the worker has only its queue URLs (0011). On a local computer (`worker-loop`, `local-integration`) its manager has no instance, so a watch would find no heartbeat and delete the queues.
- Identity: (a) a new worker argument with the manager's instance ID, set by the manager in user-data; the worker describes that instance. Pros: one call by ID, and a `terminated` instance is seen at once. (b) A new argument with the manager ID; the worker describes by the tags `dsp-ocr:role=manager` and `dsp-ocr:manager-id`. Pros: the ID that the queue names and the workers' tags already use. (c) No argument: the manager ID taken from the worker queue's name `dsp-ocr-worker-<manager ID>` (0001). Cons: parses a name into meaning.
- Local run: (i) `environment=ec2|local` on the worker too, default `ec2`, as the manager has (0022), and with `local` no watch and no EC2 client. (ii) The watch runs only when the identity argument is given. Cons: one argument with two meanings, which 0022 rejected for the manager.
- Recommended: (a) with (i). The argument's name is fixed in task 0.1 (proposed: `manager.instance`).

### Q9. The details of the worker's watch (0002, 0008, 0021)

- Context: 0002 says dead after three checks with no change, with no interval; 0021 decides the worker's failures of SQS and S3, not of EC2.
- The interval: (a) 30 seconds, the interval of the heartbeat: dead after about 90–120 seconds. (b) 60 seconds: half the calls, dead after 3–4 minutes, while results go to a dead manager's queue.
- An instance of the manager that is not found, or is `shutting-down`, `terminated`, `stopping` or `stopped`: (c) dead at once, since no heartbeat can follow; (d) a check with no change, like any other.
- A failed `DescribeInstances`: (e) not a check: logged, and the next round tries again; a failure that will not change (expired credentials, `UnauthorizedOperation`) stops the worker as 0021 does. (f) A check with no change: an EC2 outage of 90 seconds would make every worker delete a live manager's queues, which stops that manager (0022).
- The status `shutting-down` in the manager's tag is not dead: its heartbeat goes on until it has terminated its workers (design D3).
- The exit status after a dead manager: (g) 1, as for a missing queue (0021: the process ended because something it needs is gone); (h) 0.
- Recommended: (a), (c), (e), (g).

### Q10. What counts as a live manager for the safety net, and a marked manager (0002, 0008)

- Context: 0008 says "at least one live manager". 0002's available manager also needs free capacity. A manager marked for shutdown is still `active` until it reads its tag.
- (a) Live: `pending` or `running`, status `active` or `starting`, a live heartbeat by the client's rule of 0002, and not marked for shutdown; capacity does not matter. In addition, a marked manager is not available at startup either (one more condition in 0002's available manager). Pros: a full manager will receive the task later, so no manager is launched for nothing; no client sends a task to a manager that is about to stop. Cons: a change of 0002, to record.
- (b) Live = available, with capacity. Cons: every client whose managers are all full launches another manager.
- (c) As (a), but a marked manager still counts, and 0002 stays. Cons: a task can go to a manager that stops a moment later, and waits for the safety net.
- Recommended: (a).

### Q11. How often the safety net checks, and where (0008; Parameters)

- Context: the waiting loop receives with long polling of 20 seconds (0007). A manager just launched by this client is `starting`, live for 3 minutes (0002), so it is not judged dead early.
- (a) In the waiting loop's own thread, at most once every 1 minute: one `DescribeInstances` per client per minute. (b) Every 2 minutes. (c) Every round (about 20 seconds): three times the calls, and 0002 already notes the EC2 rate limit with many clients. (d) A separate thread: a second thread in the client, and the waiting loop's failure policy (0020) applied twice.
- Recommended: (a).

### Q12. A safety net launch that cannot be made (0003, 0020)

- Context: at startup, a full cap or a failed launch makes the client delete what it created and exit (0003, 0020). In the safety net the task is already in the shared input queue.
- (a) Logged, and the client keeps waiting; the next check tries again. Pros: the task is not abandoned; a slot frees up when another manager ends. Cons: a client may wait long, which 0008 already accepts (no fixed timeout).
- (b) As at startup: report and exit with status 1. Cons: the task stays in the queue with no client; a manager that later processes it finds no response queue (0001).
- The safety net uploads the JARs before it launches, as at startup (0009). An EC2 failure of the check is a failed round of the waiting loop (0020).
- Recommended: (a).

### Q13. The client's tagging of the managers (0008, 0020)

- Context: 0020 decides how `terminate` is sent at the end whatever failed, and not after expired credentials; the tagging is the second half of `terminate`.
- (a) After the message: read every manager in every state but `terminated` and tag all of them in one `CreateTags`; if the read or the tag fails, print that the managers were not marked and exit with status 1, as for a failed `terminate` message; nothing after expired credentials; tagged even if sending the message failed. (b) The same, but a failure is only logged, and the status is unchanged. Cons: the user does not learn that the managers will not stop.
- Recommended: (a).

### Q14. The tests on EC2 (process)

- Context: at most 4 instances at any moment (rule 1). `Ec2TestRun.MAX_INSTANCES_IN_A_TEST` is 2 today; it becomes 4. A global instance cap of 4 (the smallest `Settings` allows) gives a per-manager worker cap of 1.
- (a) Four tests, each its own **[AWS] [EC2]** task:
  - E1. `terminate` by tag with no task: one manager; a client with `terminate` marks it; it shuts down by the tag. At most 1 instance.
  - E2. A full run with `terminate`, cap 4: one client on the sample, one manager, one worker; the manager terminates its worker before the done message. At most 2.
  - E3. A crash: as E2 without `terminate`; once the manager has launched its worker, the test terminates the manager's instance. The worker's watch deletes the old queues and ends it; the client's safety net launches a new manager, which finishes the task. Cap 4, so at most 4 (the old manager while `shutting-down`, the old worker, the new manager and its worker).
  - E4. Scale-down and no clients: cap 5, n = 1, the sample's links. The test launches the manager itself through the client's launch code and sends the new task itself, as task 7.1 of `ec2-deployment` did, so no client's safety net runs and only this manager launches: one manager and at most 2 workers (its per-manager worker cap with a cap of 5), at most 3 instances. After the done message, the manager shuts one worker down by the hysteresis, and then shuts down with no clients.
- (b) A test per feature (about 7 launches). Cons: more time and cost for the same coverage.
- (c) Only E2 and E3. Cons: the tag alone, scale-down and no clients are not seen on EC2.
- Recommended: (a). E4 depends on Q1 (with margin 1 and 2 workers, one is shut down) and Q7 (its length). Answered: (a), P1 above.

### Q15. Which k the scale-down counts (0003)

- Context: 0003 counts k in every state but `terminated`, so that a slot is never missed on scale-up. A worker that the manager has just shut down stays `shutting-down` for some seconds, up to a minute or two. Counted in k, it makes the manager look over again.
- (a) The scale-down counts k without the workers that are `shutting-down` or `stopping` (they are already ending); the scale-up keeps the k of 0003. Pros: a worker being shut down never causes a second one to be shut down. Cons: two values of k, to record in 0003.
- (b) One k, as 0003 says; the 3 rounds of Q1 (a) usually outlast the termination. Pros: no change. Cons: if a termination takes longer than 3 rounds, a second worker is shut down for nothing.
- Recommended: (a). Answered: (a), for `shutting-down` only and only in the scale-down's decision (see the answers above).

## Capabilities

### New Capabilities

- `lifecycle-and-cleanup`: the "marked for shutdown" tag, the manager's shutdown procedure and its three triggers, the worker's watch on its manager's heartbeat and its end, and the client's safety net. Planned in `docs/roadmap.md`; the cleanup script joins it in item 11.

### Modified Capabilities

- `instance-management`: scale-down with hysteresis and which worker is shut down (0003; Q1, Q2); a manager marked for shutdown is not available (Q10); the manager writes `shutting-down`; the worker's command line gets the manager's instance ID (Q8); the log uploaded while the process runs (Q3).
- `manager`: a `terminate` message sent after the launch starts the one procedure of `lifecycle-and-cleanup`, with the workers terminated; what a local manager does not do.
- `local-application`: the waiting loop runs the safety net; `terminate` is followed by the marking of the managers.
- `system-settings`: the worker's new arguments `manager.instance` and `environment` (Q8).
- `worker`: a failure that will not change now includes the EC2 read of the heartbeat (Q9).

## Impact

- Code: `common` (`Instances`: terminate, read one instance's tags; the user-data builder: the worker's new arguments, the periodic log upload if Q3 (a); `Ec2TestRun`: 4 instances), `manager` (the scaling thread's scale-down, the heartbeat round's checks, the shutdown procedure, the workers' termination), `worker` (an EC2 client, the watch thread, the new arguments), `local-app` (the tagging at `terminate`, the safety net in the waiting loop).
- Dependencies: none new; the worker uses the `ec2` artifact that `common` already has.
- AWS: EC2 `TerminateInstances` from the manager, `DescribeInstances` from the worker, `CreateTags` from the client; four test runs on EC2 under the safety rules.
- Documents: `docs/decisions/` (0002, 0003, 0008, and those the answers touch), `docs/open-questions.md`, `docs/roadmap.md`, `docs/architecture.md` (the steps marked "Not built yet: `scaling-and-lifecycle`"), `docs/experiments/` (the EC2 runs).

## Out of scope

- The cleanup script (item 11), including the `logs/` folder.
- Two clients on EC2, two and three managers in parallel, and the timed run for the README (item 12).
- A "system-wide shutdown" that blocks new managers after `terminate` (rejected in 0008; an improvement).
- "How quickly a tag update becomes visible to everyone" (Verify): the EC2 runs record what they see, but do not measure it.
- Two regions (0009); the leftovers check covers both only as a safety net (rule 3).
- The input path with characters not allowed on Windows (Local application), from `project-skeleton`.
