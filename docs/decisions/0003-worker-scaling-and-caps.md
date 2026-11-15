# 0003 — Worker scaling and caps

- Status: accepted

## Context

The manager launches one worker for every worker-files-n messages, m − k new workers, and no more than 19 instances (assignment p. 2). In the AWS Academy environment: at most 9 running instances per region, excess instances are shut down, and 20 or more deactivate the account.

### Which instance states are counted

- The decision above counts "running instances", and k is the manager's running workers. A just-launched instance is `pending`, a terminating one `shutting-down`; at the end of a session the environment stops running instances and restarts them in the next one (`docs/aws-academy-constraints.md`). Raised as Q3 in the `ec2-deployment` proposal.

### The periodic check

- The decision above computes the target "when a new task arrives, and also in a periodic check", with no interval, and 0022 leaves the thread to a later change. Two computations at once could launch twice for the same free slot. Raised as Q4 in the `ec2-deployment` proposal.

### One instance per launch call

- `RunInstances` can launch several instances in one call (`minCount`, `maxCount`). Raised in Q18 of the `ec2-deployment` proposal.

### Scale-down

- The decision above says "when, over a sustained period, more workers are running than required, shut down one worker, and leave a small margin", with no values, and does not say how a worker is shut down or which one. The scaling round runs every 30 seconds ("The periodic check"). A worker that is shut down stays `shutting-down` for a while, and k counts it ("Which instance states are counted"). Raised as Q1, Q2 and Q15 in the `scaling-and-lifecycle` proposal; the values were an open question (Parameters).

### Two launchers that count at the same moment

- Every launch counts the system's instances and then launches one ("One instance per launch call"), but the count and the launch are not atomic across processes. Two clients, a client and a manager, or the scaling threads of two managers can each count the same free slot and each launch into it, so the total can pass the cap by up to the number of launchers that count at that moment. The settings allow a cap of up to 19, and 20 instances deactivate the account (`docs/aws-academy-constraints.md`). Found while writing the README (item 12 of `docs/roadmap.md`); it was an open question (Instance management).

## Decision

- The assignment's formula: m = ceil(number of messages in the manager's worker queue / n). Waiting messages and in-flight messages are counted together, from all of the manager's tasks.
- target = min(m, per-manager worker cap, k + free slots under the global instance cap). Launch target − k.
- Computed when a new task arrives, and also in a periodic check.
- A configurable global instance cap: 9 in the AWS Academy environment, and at most 19 according to the assignment. Before every launch, all of the system's running instances are counted in EC2 — both by the manager before it launches a worker, and by the client before it launches a manager.
- A per-manager worker cap, derived from the global instance cap: the cap minus 3 — the manager itself, and a slot reserved for another manager and one worker of its own. In the current environment: 6.
- Scale-down with hysteresis: when, over a sustained period, more workers are running than required, shut down one worker, and leave a small margin in case more tasks arrive.
- When the cap is full and there is no available manager: the client reports that the system is full and that it should be tried again later, and exits.
- When launching a manager fails: the client reports that the launch failed and that it should be tried again later.
- When launching a worker fails: the manager continues with the workers it has, and retries at the next periodic check.

### Which instance states are counted

- An instance is counted in every state except `terminated`: `pending`, `running`, `shutting-down`, `stopping` and `stopped`. This holds for the count against the global instance cap and for k. "Running instances" in the decision above means these states.
- An instance is one of the system's when it has the tag key `dsp-ocr:role` (0002, "The tags"), which every launch sets in its request (Q20 of the `ec2-deployment` proposal).

### The periodic check

- One scaling thread in the manager computes the target and launches the workers. It runs every 30 seconds, and is also woken when a job has sent the image tasks of a new task (0022).

### One instance per launch call

- Each `RunInstances` call launches one instance (`minCount` = `maxCount` = 1), right after a count.

### Scale-down

- The values: a scaling round is "over" when k − target is greater than the margin, 1 worker. After 3 consecutive rounds that are over (about 90 seconds), one worker is shut down, and the count starts again; a round that is not over resets the count. With no message in the worker queue, target is 0, so an idle manager keeps 1 worker until it shuts down with no clients (0008). The threshold and the margin are one value.
- How: the scaling thread terminates one of the manager's own workers with `TerminateInstances`, never `StopInstances`: a `stopped` worker if there is one, otherwise the one launched last. Its images in flight return by their visibility timeout (0007).
- Which k: in the decision whether to scale down, k does not count a worker that is `shutting-down`. Everywhere else the rule of "Which instance states are counted" stays: the scale-up's k, and the count of the system's instances against the global instance cap (free slots), still count a `shutting-down` worker.

### Two launchers that count at the same moment

- No change to the code: the count and the launch stay as they are, and nothing serializes the launchers.
- It is documented. The README's settings recommend a cap of 9, and explain that with a cap close to 19, two launchers that count at the same moment can pass 20 instances. The README's section on races between clients says that the assignment allows us to assume there are no such races (assignment p. 8).

## Why

- A formula based on all the messages in the queue: the assignment says the manager "checks the SQS message count"; all of the manager's workers receive from the same queue, so the load is what is in the queue. In-flight messages are counted too, because otherwise the number drops while the workers receive.
- Checking against EC2 before launching: according to the Learner Lab Readme, excess instances are launched and then shut down, and 20 instances deactivate the account.
- A derived cap: with two managers, neither is left without workers, because the cap reserves a slot for a second manager and one worker of its own. Derived and not hard-coded, so that it updates if the cap changes.
- With three managers this holds only partly. The cap reserves a slot for one more manager, not for two: if the first manager has taken its full per-manager worker cap, a third manager may wait with no worker until the first one scales down. Correctness is not affected, since every task still finishes when the first manager's workers are shut down and their slots become free; only parallelism is. This is a known limitation, and it was decided to accept it.
- Hysteresis: saves money ("efficient", assignment p. 1) without shutting down and launching workers over and over. This is an addition beyond the assignment.

### Which instance states are counted

- According to the Learner Lab Readme, running instances are stopped at the end of a session and restarted at the start of the next one, so a stopped instance will run again. Counting it keeps the cap true after the restart.
- `pending` and `shutting-down` are counted, so the count never misses an instance that is about to run or still holds its place.
- `dsp-ocr:role`: every instance of the system has it from its launch request, a manager and a worker alike, so one filter finds them all.

### The periodic check

- Every launch from one thread: two computations never run at once, so they never launch twice for the same free slot, with no lock.
- The EC2 calls do not run in the task's jobs, so they do not delay the work of a task (0022).
- 30 seconds: the interval of the heartbeat (0002).

### One instance per launch call

- The count is never older than one launch, and there is no partial launch to read back.

### Scale-down

- Margin 1: a burst of new tasks finds a warm worker, instead of waiting 1–2 minutes for one to boot. 90 seconds: longer than the gap between two tasks of a client, and short enough that idle workers do not run long.
- `TerminateInstances` from the manager: one call, no new mechanism, and it also ends a stuck worker. The work in flight is redone, and a duplicate result is harmless (0005). A `stopped` worker first, because it does no work and only holds a slot.
- A `shutting-down` worker out of the scale-down's k: it is already ending, so counting it would make the manager look over again and shut a second worker down for nothing.
- A `shutting-down` worker still counted against the cap: the instance still exists until it is `terminated`. Without it, the manager could launch a new worker into a slot that has not been freed yet, which is exactly what "Which instance states are counted" prevents.

### Two launchers that count at the same moment

- The assignment allows us to assume that there are no races between clients (assignment p. 8), the same assumption that 0001 uses for creating the shared input queue.
- With the recommended cap of 9, the overshoot is at most the number of launchers that count at the same moment, far below 20; AWS Academy also shuts down instances beyond 9 in a region (`docs/aws-academy-constraints.md`).
- The cap is a setting, so the risk is in the value, and the README tells whoever sets it.

## Options considered and rejected

- m based on the new task only: a new task waits behind earlier tasks.
- A fixed cap of 2 workers per manager: does not limit the overall total, because the number of managers is not limited; and contradicts the formula.
- Hard-coded parameters instead of the values from the client: contradicts the requirement.
- Relying on the launch call failing: the instances are launched and only afterwards shut down.

### Which instance states are counted

- `pending` and `running` only: a stopped instance would come back running in the next session, beyond the cap.
- `pending`, `running`, `shutting-down` and `stopping`: the same problem with `stopped`.

### The periodic check

- The computation in the task's job after its split, with a scheduler for the periodic check and a lock around the computation and the launch: EC2 calls inside a task's sequence delay its results, and two places compute.
- 60 seconds: a new task with no worker would wait longer for its first worker.

### One instance per launch call

- One call with `maxCount` = target − k: fewer calls, but a partial launch must be read back, and the count is checked once for many instances.

### Scale-down

- Margin 0 and 2 minutes: no idle worker at all, but a new task right after the scale-down waits for a worker to boot.
- Margin 1 and 5 minutes: almost never shuts down and relaunches, but pays for idle workers longer.
- A graceful stop: the manager writes a tag on the worker, which finishes its images and exits. No lost work and the log kept, but a new tag key and a new path in the worker, and a stuck worker never stops, so `TerminateInstances` is still needed.
- One k for everything, as "Which instance states are counted" says: if a termination takes longer than 3 rounds, a second worker is shut down for nothing.
- A `shutting-down` worker left out of the cap as well: a new worker could be launched before the old one's slot is free, past the cap.

### Two launchers that count at the same moment

- Lowering the highest allowed `instances.global.cap` (for example to 9 or 15): one change in `Settings`, but the assignment's 19 is no longer reachable, and the margin is an estimate of how many launchers count at once, not a proof.
- A lock that every launcher takes before it counts (an S3 object with a conditional write, or a FIFO queue as a token): the cap holds exactly, but a new mechanism in every launcher, with its own failure cases (a holder that crashes), more to explain, and a late change before the submission.
- Counting again after the launch and terminating the excess: the overshoot lasts seconds, but the momentary count still passes the cap, which is what deactivates the account.

## Consequences

- The formula uses approximate SQS counters, and this is sufficient for this purpose.
- With three managers in parallel (0015), a third manager may wait with no worker until the first one scales down. Accepted as a limitation of parallelism, not of correctness (see Why).

### Which instance states are counted

- A forgotten stopped instance holds a slot until the cleanup script terminates it (0008). A terminating worker holds its slot for a short while.
- A stopped worker is counted in k, but does no work; the system never stops its instances (0008), so this happens only at the end of a session.

### The periodic check

- One more thread in the manager, beside those of 0022 and the heartbeat thread (0002).

### One instance per launch call

- Launching 6 workers takes 6 calls and 6 counts.

### Scale-down

- The scaling round keeps a count of the rounds that were over; only its one thread touches it.
- Two values of k: one for the decision to scale down, without `shutting-down` workers; one for the scale-up and the cap, with them. A test proves that a `shutting-down` worker is not counted in the scale-down and still holds its slot against the cap, so no worker is launched into it.
- A worker that is terminated from outside leaves its log up to its last 30 seconds (0024, "The log while the process runs").

### Two launchers that count at the same moment

- A cap close to 19 is safe only under the assumption of no races. The assumption of the assignment is about clients; a client and a manager, or two managers, can also count at the same moment, and nothing prevents it. With the cap of 9 this stays far below 20.
- The cap can still be set to 19; the README is what warns against it.
