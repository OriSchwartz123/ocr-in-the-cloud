# Scale-down, shutdown and recovery on EC2 (tasks 6.1 to 6.4 of `scaling-and-lifecycle`)

Date: 2026-11-15. Region `us-east-1`, SDK 2.57.0, image `ocr-base-v2` (`ami-0247297c5341a7583`), manager and worker `t3.small`, the JARs of `dist/` built at commit `31fa734` (the commits after it change tests and the visibility of one method, and, after E4, `PeriodicTask`). Each test runs on request with `mvnw.cmd -Paws-tests verify -pl local-app -Dtest=<class>`, after `mvnw.cmd install`. Safety in every run: before it, the region had no instance and no queue but an empty `dsp-ocr-input`, and nothing under `tasks/`; a guard at every poll stops the run above 4 instances that are not `terminated`; a `finally` terminates (never stops) whatever is left; the run ends with the leftovers check of `us-east-1` and `us-west-2`, and the queues and `tasks/`; and `mvnw.cmd -Paws-leftovers verify` after it. In the runs that passed (E1, the second run of E2, E3, E4) the `finally` had no instance to terminate; in the first run of E2, which failed, it ended the manager. Times are UTC, from the logs and the polls of the test.

## E1 (6.1): `terminate` by the tag alone — `TerminateByTagAwsTest`, run `e1-f97229fb`, 123 s

- **What:** one manager (`i-05eaa276e704bb82f`, cap 4), launched by the client's step and marked by the client's marking, with no `terminate` message and no task.
- **Result:** the manager was `active` at 12:06:31, marked at 12:06:36.8, wrote `dsp-ocr:status=shutting-down` 27 seconds after the mark (the next heartbeat round, at 12:07:02), deleted its queues, exited with 0, and its instance was `terminated` 64 seconds after the mark. The mark was never overwritten. Its log in S3 names the client and the shutdown (`the manager shuts down (the instance is marked for shutdown by client …)`, `the manager has no worker to terminate`, `the manager has shut down`).
- **Leftovers:** none.

## E2 (6.2): a full run with `terminate` — `ManagerEndsWorkerAwsTest`

- **The first run (`e2-a4736d44`) failed in the test**, at a `NullPointerException`: the test read the manager ID of the manager's tags once, before the manager had written it. Nothing of the product was at fault; the `finally` ended both instances, and the leftovers were none. The test now reads it again in every round.
- **The second run (`e2-54abfb73`) passed, 140 s.** Manager `i-047b4b836392221c6`, worker `i-0d1297ace7be40235`, 2 instances.
  - **The order in the manager's log:** the task finished (summary file written, done message sent) at 12:18:49.1; the shutdown began at 12:18:53.0 (the `terminate` message of the client, a moment before its mark); the manager terminated its worker at 12:18:53.7; then it deleted its queues and ended. The client's `terminate` comes after its done message, so the shutdown starts after the task is finished: the done message first, and then the termination of the worker. The order of a task that completes during a shutdown (the termination first) is the test of task 4.3 (`ManagerLifecycleTest`), not run on EC2: a mark in the middle of a run would make the client's safety net launch a third instance (0002, "a known limitation").
  - **Who ended them (EC2):** the worker `Client.UserInitiatedShutdown` (the manager's call, 12:18:53 GMT); the manager `Client.InstanceInitiatedShutdown` (user-data). The manager was `terminated` at 12:19:36.
  - **The worker's log in S3:** there, 6,986 bytes, written at 12:19:00. **It does not prove the periodic upload.** The worker's process lived 21 seconds (12:18:37 to 12:18:58), less than the 30 seconds of the loop; it went on for 5 seconds after the call to `TerminateInstances` (the operating system takes seconds to stop it), saw its manager's queues deleted, exited, and the final upload of user-data ran. The periodic upload was verified in E4.
  - **The output:** 24 lines, the same links in the same order as `out/local-integration.html`; 4 lines differ, all of `barcodesoft.com`: `HTTP 404` here, `failed after 3 attempts` in the local file, which was written before the fix of 0013 (`ec2-deployment`, task 9.2).
  - **Leftovers:** none.

## E3 (6.3): the crash of a manager — `ManagerCrashAwsTest`, run `e3-00f9ab0a`, 198 s

Manager 1 (`i-01dad902c3480f929`) was terminated from outside (`TerminateInstances`, no message and no mark) at 12:25:48.4, when its worker 1 (`i-0716c983f25bd3d8b`) was `running`. The guard of 4 instances never tripped; 4 instances were launched in all (the peak was not recorded in this run).

| # | Event | Time |
|---|---|---|
| 0 | the client sent its task | 12:25:15.6 |
| 1 | manager 1 terminated from outside (EC2: `Client.UserInitiatedShutdown`); `shutting-down` seen 12:25:51.8 | 12:25:48.4 |
| 2 | worker 1 declared its manager dead: `its instance … is terminated` | 12:26:40.0 |
| 3 | the client's safety net found no live manager | 12:26:16.7 |
| 3 | manager 2 (`i-0855ed504eb529c26`) launched (`LaunchTime`) | 12:26:19 |
| 4 | the task visible again in the shared input queue (a poll of the test) | 12:25:54.6 |
| 4 | manager 2 started the task | 12:26:43.5 |
| 5 | the client received the done message | 12:27:24.2 |

- **Worker 1 (2):** its process started at 12:26:09.6 and its first read of the manager's instance, 30 seconds later, found the instance `terminated`, so it declared it dead **at its first read**: the path "an instance that has ended is dead at once". The path of three reads with no change of the heartbeat was **not** exercised on AWS, since `TerminateInstances` ends the instance and the instance is never seen alive with a stale heartbeat; it is tested on the fakes. It deleted manager 1's queues and exited (the log has `thread processing-N did not end` and the leak warnings of Tesseract, which a process that ends in the middle of OCR prints).
- **The safety net (3):** it checks once a minute, so its first check came 61 seconds after the task was sent, 28 seconds after the crash, and launched at once.
- **The task in the queue (4):** a hypothesis, not a finding, since the last extension of manager 1's task message is in no log (manager 1 has none, and the extender does not log its calls).
  - **The data:** manager 1 was terminated at 12:25:48.4; manager 2's process was ready at 12:26:43.0 (54.5 s later), and it started the task at 12:26:43.5, 55.0 s after the crash.
  - **What the 55 seconds does and does not show:** the extender extends every 20 seconds, so the last extension was 0 to 20 seconds before the crash, and the visibility timeout (60 seconds from it) ended 40 to 60 seconds after the crash. 55 seconds is inside that range, so it is consistent with the message returning when the visibility timeout ended. It does not show it: manager 2 could not receive the message before it was ready, 54.5 seconds after the crash, so the task start is bounded by manager 2's own startup, and the timeout may have ended anywhere in the 40 to 54.5 seconds before it.
  - **The poll that saw the task visible 6 seconds after the crash (12:25:54.6):** it is far earlier than the range above allows, so it was probably noise of the approximate counters of SQS (`ApproximateNumberOfMessages=1`, `ApproximateNumberOfMessagesNotVisible=0`, which can lag), and not the return of the message. This too is a hypothesis; the data cannot settle it.
  - **To settle it:** log the extender's calls at the manager (or read `ChangeMessageVisibility` in CloudTrail), and poll the queue's counters together with a `ReceiveMessage` of the test, which does not rely on the approximate counters. It is in `docs/open-questions.md`.
- **Worker 2 and the cap:** manager 2 computed `free places=2, target=1` and launched worker 2 (`i-0b7ba434e78d7f70b`) in its first round, at 12:26:45; there is no `cap is reached` line in its log. Worker 2 did not wait for a later round.
- **The output:** 24 lines, 4 differ as in E2. Manager 2 was then marked by the test, as a client's `terminate` would, so that its logs and worker 2's are complete.
- **Manager 1's log: there is none in S3.** Its process ran about 10 to 15 seconds before it was terminated (manager 2 took 19 seconds from launch to process start), less than the 30 seconds of the periodic upload. **Did it receive the task before it was terminated?** Yes, by indirect evidence: worker 1 was launched with manager 1's manager ID at 12:25:45, and a manager launches a worker only when its worker queue holds messages, that is, after it received the task and split it. So E3 tested the crash of a manager **in the middle of a task** (after the split, before the results), and not a crash before it received a task. Not tested on EC2: a crash before the task is received (the task then simply stays in the queue).
- **Leftovers:** none; all four instances were `terminated` before the `finally`.

## E4 (6.4): scale-down and a manager with no clients — `ScaleDownAwsTest`, run `e4-f04de1aa`, 445 s

Cap 5 (a per-manager worker cap of 2), `worker-files-n` 1, so a target of 2 for the 24 links; the client ran in the test's process with no `terminate`. 3 instances at most.

- **The first run failed in the test, not in the product:** the assertion compared the last line of the worker's log with the time of the termination, and an idle worker writes no line. The assertion now compares the time the object in S3 was last written.
- **(1) Scale-down:** the task finished at 12:33:57.7. At 12:35:24.5 the manager logged `3 rounds in a row with 2 workers and a target of 0: shutting down the worker i-049614483a65775b6 (running)` (86 seconds after the task finished), the worker that was launched last, and kept the other. EC2: `Client.UserInitiatedShutdown` at 12:35:24 GMT; `shutting-down` at 12:35:25.8, `terminated` at 12:35:59.8.
- **(2) The manager with no clients:** at 12:39:26.9 the manager logged `the manager shuts down (no clients for 329 seconds (the limit is 300))`: the check is every 30 seconds, so the shutdown is between 300 and 330 seconds after the last task. It terminated its remaining worker (`i-088a705b321279855`) at 12:39:27.7 (`UserInitiatedShutdown`); the worker was `terminated` at 12:39:51.7. The manager was `shutting-down` at 12:39:48 and `terminated` at 12:40:01.7 (`Client.InstanceInitiatedShutdown`).
- **(3) The periodic upload (0024):** the log of the worker that scale-down terminated is in S3, 3,115 bytes, **written at 12:35:23, one second before the termination** at 12:35:24.5. The worker ran for 95 seconds and was terminated from outside, so no final upload ran: this is the periodic upload of every 30 seconds. Its last log line is at 12:33:57.4, 87 seconds earlier, since it was idle.
- **The ERROR found and fixed:** at 12:39:27 the manager's log has `ERROR scaling: a round failed` with an `AbortedException` and its stack: the scaling thread was inside a call to EC2 when the shutdown closed it, and `close()` interrupts. No harm, but an error with a stack trace in every shutdown that falls in a round. `PeriodicTask` now logs a round that fails while it is closing as information (`a round was cut short by the shutdown`), with a test written first (`PeriodicTaskTest`).
- **The output:** 24 lines, 4 differ as before. **Leftovers:** none; every instance was `terminated` before the `finally`.

## What was not shown on AWS

- The heartbeat of the manager going stale with the instance still alive, so the worker's three reads with no change (E3 ended in "the instance has ended").
- A crash before the manager received the task.
- A task that completes during a shutdown, in the order of 0008 (tested on the fakes, `ManagerLifecycleTest`).
- Whether the task returned to the shared input queue exactly when the visibility timeout ended: a hypothesis only, the last extension of manager 1 is in no log (`docs/open-questions.md`).
