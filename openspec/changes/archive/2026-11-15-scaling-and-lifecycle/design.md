# Design

## Context

- See `proposal.md` for the why and the scope. Every answer to Q1–Q15 is recorded: in `docs/decisions/` (0002, "A live manager, and a manager marked for shutdown"; 0003, "Scale-down"; 0008, its new subsections; 0024, "The log while the process runs") and as P1 of the proposal (Q14). The Q numbers below point to the question each choice answers. Nothing is open.
- What exists (from `ec2-deployment`):
  - `common`: `Instances` (describe the system's instances, the managers, the workers of one manager, by tag, and `terminate`; `tag` for one instance), `Launcher` (count, cap, hard limit of 19, one instance per call), `UserData` (the script per role), `Extender`; in the tests `FakeEc2` and `Ec2TestRun` (`MAX_INSTANCES_IN_A_TEST = 2`).
  - `manager`: `ManagerStop` with `requestShutdown()` (only the `terminate` message calls it, from the input thread); `Manager.shutDown` waits until every task has ended (`Tasks.awaitAllPlacesFree`), deletes the two queues and returns 0; no tag, no worker terminated. `ManagerTags.writeHeartbeat` writes the heartbeat and the number of clients; `PeriodicTask` runs a round on one thread and catches everything; `Scaler` scales up only. `TaskJobs.finish` writes the summary file and sends the done message as soon as a task has every result.
  - `worker`: no EC2 client; it ends only on a failure that will not change (0021), for example when its manager's queues are deleted.
  - `local-app`: `TaskRun.ensureManager` (read once, judge by `ManagerAvailability.available`, upload the JARs, launch), `waitForDone` (long polling, a failed round waits 20 seconds, 0020), `sendTerminate` (the message only).

## Goals / Non-Goals

**Goals:**

- Every trigger of a manager's shutdown leads into one procedure in one place, so that the order of 0008 is implemented and tested once.
- Every lifecycle rule runs on the fakes first (`FakeSqs`, `FakeS3`, `FakeEc2`, test clocks and short intervals); EC2 only confirms it (E1–E4, Q14).
- No new thread in the manager and the client; one new thread in the worker.

**Non-Goals:**

- Everything in "Out of scope" of the proposal. No change to the message protocol: no new message type, no new queue.

## Decisions

### D1. The EC2 code in `common`

- `Instances.byId(instanceId)`: one instance by its ID, with its state and tags, or empty if EC2 no longer lists it. Used by the manager's heartbeat round (D3) and the worker's watch (D7).
- `Instances.tag(Collection<String> ids, Map<String,String> tags)`: one `CreateTags` for several instances, for the client's marking (D8). The existing one-instance `tag` stays.
- `Instances.MARKED_FOR_SHUTDOWN = "dsp-ocr:marked-for-shutdown"` (Q4).
- `PeriodicTask` moves from `manager` to `common`, unchanged, so that the worker's watch uses the same catch-everything round (0021, "Extending the visibility timeout": an exception cancels every later run). This is how the extender moved in 0022.
- `FakeEc2` gets what the new calls need: describe by ID, `CreateTags` on several IDs, terminate that moves an instance to `shutting-down` and then `terminated` on request of the test.
- Alternatives: a copy of `PeriodicTask` in the worker — two copies of the same catch; the worker calling `Ec2Client` directly — no fake, no shared filter code.

### D2. One shutdown in the manager (0008)

- `ManagerStop.requestShutdown(String trigger)` records the first trigger and ignores the rest; the three triggers call it: the input thread for a `terminate` message (as today), and the heartbeat round for the tag and for no clients (D3). The main thread, woken from `await`, runs the procedure. Only the main thread runs it, so the steps never interleave.
- The procedure (0008; Q5 (a)):
  1. On EC2, `CreateTags` `dsp-ocr:status=shutting-down` (a failure is logged; the procedure goes on, because the client also excludes a marked manager, Q10).
  2. The input thread stops receiving. It checks the request before it waits for a place, after it gets one, and after every receive; a new task returned after the request is released with visibility timeout 0 and its place freed (Q6). It is not interrupted, since an interrupt does not end a long poll (the comment in `Manager.awaitThreads`).
  3. `Tasks` enters a "shutting down" mode. In it, the job that records the last result of a task marks the task "results complete" and does not call `finish`. The main thread waits until every active task is "results complete" (a task that is given up, or ends with an error done message, leaves `Tasks` as today).
  4. The scaling thread is closed, so no worker is launched after this; then every worker of the manager is terminated (D5's call, all of them).
  5. The main thread hands each task its `finish` job, through the pool as today, so the retries of a failed summary file or done message (0022) are unchanged; then waits until every place is free.
  6. The heartbeat thread is closed only now (D3), then the other threads; the two queues are deleted; the process exits with 0, and user-data uploads the log and terminates the instance (0024).
- A failure that will not change during the procedure ends the manager with status 1, as today (0022).
- With `environment=local`: steps 1 and 4 do nothing, and only the `terminate` message triggers a shutdown (the heartbeat round does not run, 0022).
- Alternatives: each trigger with its own path (three copies of the order); Q5 (b), each task finishing at once (needs a change of 0008).

### D3. The heartbeat round (0002, 0008; Q4, Q7)

- One round of the existing heartbeat thread, every 30 seconds: (1) write the heartbeat and the number of clients, as today; (2) `Instances.byId` of its own instance: if `dsp-ocr:marked-for-shutdown` is there, request the shutdown and log its value, the client ID (Q4 (a)); (3) if the number of active tasks has been 0 since a time 5 minutes or more before now, request the shutdown (Q7). The time is kept by the round itself, from the manager's clock, starting at startup and set again whenever a round sees a number of active tasks greater than 0.
- The round goes on after the request, so the heartbeat keeps changing until the workers are terminated (D2 step 6), and the workers do not judge the manager dead during a long shutdown.
- A failed read of the tags is logged, and the next round reads again; a failure that will not change stops the manager (0022).
- Alternatives: the no-clients check in the scaling thread (two threads would request a shutdown on EC2; the heartbeat round already owns the tags); a third thread (one more thread for a check of microseconds); reading the tag from instance metadata (Q4 (b)).
- Limit: the no-clients time is measured in rounds of 30 seconds, so the shutdown starts between 5 and 5.5 minutes.

### D4. The manager's status tag

- `ManagerTags.writeStatus("shutting-down")`, called by D2 step 1. The heartbeat round never writes the status, so it cannot overwrite it.

### D5. Scale-down in the scaling round (0003; Q1, Q2, Q15)

- The same round of `Scaler` that launches: it computes m and target as today. If target > k, it launches (as today) and resets the count. Otherwise, it computes k' = the manager's workers that are not `shutting-down` (Q15; a `stopping` worker is still counted); if k' − target > 1 (the margin, Q1), the round is over and the count grows; otherwise the count is reset. At 3, it terminates one worker and resets the count.
- The worker: a `stopped` one if there is one, otherwise the latest `LaunchTime` (Q2). `TerminateInstances`, never `StopInstances`.
- k' is used only for the decision to scale down. The scale-up's k and the count of the system's instances against the global instance cap keep every state but `terminated` (0003, "Which instance states are counted"), so a `shutting-down` worker still holds its slot, and no worker is launched into it until the instance is `terminated`. `ScalerTest` proves both sides, by the scenarios of "A worker that is shutting down" (`instance-management`).
- The count is a field of `Scaler`, touched only by its one thread, so it needs no lock.
- A failed termination is logged, and the next round tries again from a count of 0.
- Alternatives: a separate scale-down thread (two threads deciding about the same workers, against 0003's one thread); a terminated worker chosen at random (not explainable, and a stopped worker would be kept).

### D6. user-data uploads the log while the process runs (Q3)

- The script reads the instance ID before `java` (it now does it after), starts a background loop that uploads the log every 30 seconds to `logs/<role>-<instance ID>.log`, runs `java`, kills the loop, makes the final upload and runs `shutdown -h now`, as today, with no `set -e` (0024).
- The measurement's own loop (`WorkerMeasurementAwsTest`) becomes unnecessary; it is left as is, because the measurement is done.
- `UserDataTest` checks the order: the ID, the loop, `java`, the kill, the upload, the shutdown last.
- Alternative: the Java process uploads its own log (a second writer of the same object, and code in every component for a script's job).

### D7. The worker's watch (0002, 0008; Q8, Q9)

- `WorkerArguments`: `manager.instance` (required with `ec2`) and `environment` (default `ec2`), as `ManagerArguments` does (0022). With `local` there is no EC2 client and no watch.
- A `PeriodicTask` of 30 seconds (D1): `Instances.byId(managerInstance)`. Empty, or a state of `shutting-down`, `terminated`, `stopping` or `stopped`: dead (Q9 (c)). Otherwise it compares `dsp-ocr:heartbeat` with the value of the last read: a change resets the misses; no change adds one; at 3, dead (0002). The first read only sets the value. A failed read counts nothing (Q9 (e)); a failure that will not change stops the worker through `WorkerStop` (0021).
- On dead: `WorkerStop.stop("the manager … is dead")` first, so that the processing threads end and send nothing more; then delete the worker queue and the results queue, ignoring `QueueDoesNotExist`; then the usual end of the worker, with status 1 (Q9 (g)). Nothing in S3.
- The manager passes its instance ID in `UserData.forWorker` (Q8 (a)).
- Alternatives: by the manager ID and tags (Q8 (b)); by the queue's name (Q8 (c)); the watch in a processing thread (a long OCR would delay it).

### D8. The client marks the managers (0008; Q13)

- After `sendTerminate`, whatever its result, unless the credentials expired: `Instances.managers()` (every state but `terminated`), then one `CreateTags` with `dsp-ocr:marked-for-shutdown=<task ID>` on all of them; none, no call. A failure of either call prints that the managers were not marked and the reason, and makes the status 1; expired credentials print as usual (0020).
- Alternative: tagging only `running` managers — a `pending` manager would miss the mark and run until it has no clients.

### D9. The client's safety net (0008; Q10, Q11, Q12)

- `ManagerAvailability.live(found, now)`: `pending` or `running`, status `active` or `starting`, a live heartbeat by the existing rule, and no mark. `available` = `live` and clients < capacity (Q10 changes `available` by the mark).
- In `waitForDone`, after each round: if a minute or more has passed since the new task was sent or the last check (the client's clock), read `Instances.managers()`; if none is `live`, call the launch part of `ensureManager` (upload the JARs, launch through the same launcher with the same tags and user-data). A full cap or a failed launch is logged and the loop goes on (Q12); unlike at startup, nothing is deleted.
- An EC2 failure of the check is a failed round (log, 20 seconds, next round); expired credentials and a permanent access failure stop the client (0020).
- Alternatives: a thread of its own (Q11 (d)); a check every round (Q11 (c)).

### D10. The tests (rules 1–4 of the proposal; Q14)

- Local, on the fakes, with intervals of milliseconds and test clocks: every scenario of the delta specs. In particular, `ManagerEc2Test` for the three triggers and the order of D2 (A complete before B, no done message before the termination of the workers); `ScalerTest` for the count of D5; `WorkerTest` for the watch; `TaskRunEc2Test` for the marking and the safety net.
- On EC2: E1–E4 of Q14, each its own **[AWS] [EC2]** task, with the run's tag, the system's names (P2 of `ec2-deployment`), and `Ec2TestRun` with `MAX_INSTANCES_IN_A_TEST = 4` (rule 1): before a launch, the region's instances that are not `terminated` plus the planned instances must be at most 4. Each test plans the most its scenario can reach (E1: 1; E2: 2; E3: 4; E4: 3), and its global instance cap bounds what the system itself launches (4, or 5 in E4 with no client and one manager).
- Every test terminates in a `finally` by the run's tag and the manager IDs of the run (E3 has two), waits until `terminated`, and ends with the leftovers check in both regions (rules 2, 3), then the checks of P2 (`dsp-ocr-input` empty; no `dsp-ocr-worker-*`, `dsp-ocr-results-*` or `dsp-ocr-response-*` queue; nothing under `tasks/`). The logs in `logs/` are kept and listed.
- The new manager of E3, launched by the client's safety net, carries the run's tag, because the safety net uses the client's launcher, which the test builds with the run's extra tags (D2 of `ec2-deployment`).

## Failure cases

- **A manager dies** (its instance ends, or its process exits on a failure): its task messages return by their visibility timeout (0008); its heartbeat stops changing, so its workers judge it dead after about 90–120 seconds, or at once if its instance is `shutting-down` or `terminated` (D7), delete its queues and end; the client's safety net launches a manager if none is live (D9). Tested on EC2 in E3.
- **A manager dies during its shutdown**: the same; its tasks return to the shared input queue, and their clients' safety net finds no live manager.
- **A worker dies**: its message returns by its visibility timeout (0007); the scale-up launches a replacement, and the scale-down never counts it again (D5).
- **A manager stalls** while its heartbeat thread runs: not detected (0002, "one can only reduce the error"). A stalled shutdown keeps its instance until the cleanup script.
- **EC2 cannot be written but can be read**: the workers see no change in the heartbeat and delete a live manager's queues; the manager then stops on a missing queue (0022) and its tasks go to another manager. Correctness holds; the work is redone.
- **EC2 cannot be read**: the workers count no miss (Q9 (e)); the manager does not see its mark until EC2 returns; the client's check fails as a round (0020).
- **The termination of the workers fails** at the shutdown: logged; the manager goes on, deletes its queues, and its workers end on the missing queue (0021), after which user-data terminates them (0024). A `stopped` worker that was not terminated stays until the cleanup script.
- **A client marks while a client launches**: a manager launched after the marking is not marked and serves the new client (0008: after `terminate` a new client can launch a manager).
- **A task in the shared input queue when the last manager shuts down**: its client's safety net launches a manager within about a minute after the old one is `shutting-down` (D9).

## Scalability and threads

- Manager: no new thread. The heartbeat round makes one more EC2 call (the describe of its own instance) every 30 seconds; the scaling round decides scale-down from the counts it already reads, and one `TerminateInstances` per shutdown of a worker.
- Worker: one new thread, the watch, and one `DescribeInstances` every 30 seconds per worker; with the global instance cap of 9, at most about 16 such calls a minute in all. With many more workers this approaches the EC2 rate limit (0008, "Consequences").
- Client: no new thread; one `DescribeInstances` per minute while it waits, and one or two calls at `terminate`. With very many clients, the rate limit of 0002's "Consequences".

## Risks / Trade-offs

- [An instance left running costs budget, and 20 deactivate the account] → the cap of 4 (5 in E4, with one manager and no client), the pre-launch check of at most 4 instances, termination in `finally`, the leftovers check in both regions, a stop for approval before each EC2 task, and shutdown from inside set to terminate.
- [A shutdown that never ends keeps an instance] → every wait in D2 depends on results that the workers produce, and a result that never comes ends after 3 receives (0007); a stalled manager is a known limit.
- [The tag is a hint, not immediately visible (0002)] → a client that just marked may still see the manager `active` for a while; the safety net and the `shutting-down` status cover it. The EC2 runs record what they see.
- [The worker's watch can delete a live manager's queues when EC2 writes fail] → accepted as above; the task is redone, never lost.
- [The no-clients time and the hysteresis are guesses until measured] → constants with tests, changed only through their decision.
