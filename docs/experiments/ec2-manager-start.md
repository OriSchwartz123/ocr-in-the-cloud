# One manager on EC2, with no task (task 7.1 of `ec2-deployment`)

Date: 2026-11-14. Region `us-east-1`, SDK 2.57.0, image `ocr-base-v2` (`ami-0247297c5341a7583`), `t3.small`, global cap 4. Run with `mvnw.cmd -Paws-tests verify -pl local-app -Dtest=ManagerOnEc2AwsTest` (the test is `local-app/src/test/java/dsp/ocr/localapp/ManagerOnEc2AwsTest.java`), approved by the student. Account ID and bucket name are left out of this record.

## What the test does

- Before: the checks of P2 and rule 1 (no instance in the region that is not `terminated`, no instance of the system, `dsp-ocr-input` empty).
- Launches ONE manager with the client's own step, `TaskRun.ensureManager` (upload of the JARs from `dist/`, the tags of `starting`, the launch), with the run's tag `dsp-ocr:test-run=m1-48aca30c`.
- Reads the tags right after the launch, and when the status is `active`; reads the credit mode; reads the heartbeat twice, 35 seconds apart; sends a `terminate`; waits for `terminated`; reads the manager's log from S3. In a `finally` it terminates what the run launched and checks both regions.

## Results

- Launched `i-040f1a600890df148` (`pending`), 2026-11-14 at 21:43:23 by the client's clock. Tags right after the launch: `role=manager`, `status=starting`, `clients=1`, `capacity=2`, `heartbeat=21:43:23Z`, `Name`, and the run's tag.
- Tags written by the manager, found at 21:44:54Z: `status=active`, `clients=0`, `capacity=2`, `manager-id=1f29157a-aba5-4697-947f-c2e56baadee6`, `heartbeat=21:44:54Z`. The run's tag was still there.
- Credit mode: `cpuCredits=standard`.
- Heartbeat: `21:44:54.497Z` then `21:45:24.801Z`, 30.3 seconds later, so the heartbeat thread works on EC2.
- Times: EC2's `LaunchTime` is `21:43:54Z`; the manager's process started at 21:44:47 (53 seconds after the launch: the boot of the instance and the download of the JAR by user-data). The first tags were written 7 seconds later. So a client that reads the tags in the first minute sees `starting`, as 0002 expects.
- The manager's log, `logs/manager-i-040f1a600890df148.log`, has: the settings line with `credentials: INSTANCE_PROFILE`, `manager.clients.n: 2`, `worker.files.n: 5`, `instancesGlobalCap=4`; `manager <ID> started at 2026-11-14T21:43:54Z on the instance i-040f1a600890df148` followed by the URLs of its three queues; the `terminate` sent at 21:45:35.037Z, "after the launch at 21:43:54Z; the manager shuts down"; and "the manager has shut down" at 21:45:40.
- The log has one line, "thread results did not end; it is left to the end of the process", at the info level: the results thread was in a long poll when the manager ended (the expected case of the manager's end, `Manager.awaitThreads`, after a shutdown).
- The instance became `terminated` (shutdown from inside terminates, 0008, 0024) about 5 seconds after the manager's last line. The test took 169.6 seconds.
- After the run: `Ec2TestRun.close()` found nothing to terminate and its leftovers check of both regions passed; no `dsp-ocr-worker-*`, `dsp-ocr-results-*` or `dsp-ocr-response-*` queue and no object under `tasks/` was left; `mvnw.cmd -Paws-leftovers verify` passed.

## Meaning

- The EC2 side of the manager works: the instance ID from the metadata service and the `LaunchTime` from EC2 (the log names both), the tags of 0002, the heartbeat, the credentials from the instance profile, and the shutdown on `terminate` that ends with the instance `terminated` and its log in S3.
- The launch time and the `terminate`'s send time are both on the AWS clock: the message sent at 21:45:35 was taken as sent after the launch.

# A terminate sent while the instance boots (task 7.2)

Date: 2026-11-15. Same setup as above, approved by the student. Test: `ManagerOnEc2AwsTest.aTerminateSentWhileTheInstanceBootsShutsTheManagerDown`, run id `m2-47324d4f`, ONE instance, `i-00fa9cc8c24ea4be1`.

- The client's step launched the manager; the test then created the shared input queue (as the client does at its startup) and sent a `terminate` at once, before the instance had started its process.
- The manager's log (`logs/manager-i-00fa9cc8c24ea4be1.log`):
  - `started at 2026-11-15T07:04:17Z on the instance i-00fa9cc8c24ea4be1` (the `LaunchTime` from EC2, 07:04:17Z), and the process started at 07:04:55.
  - `a terminate message of client ... was sent at 2026-11-15T07:04:17.733Z, after the launch at 2026-11-15T07:04:17Z; the manager shuts down` (07:05:07).
  - `the manager shuts down: it receives no new task and waits for the tasks it has`, then `the manager has shut down` at 07:05:12.
- The instance became `terminated`. The test took 140.5 seconds. After it: the manager's worker queue and results queue were deleted (no `dsp-ocr-worker-*`, `dsp-ocr-results-*` or `dsp-ocr-response-*` queue, no object under `tasks/`), a read of every instance in both regions found none that is not `terminated`, and `mvnw.cmd -Paws-leftovers verify` passed.
- Meaning: the rule of 0008 works on EC2. A `terminate` sent after the launch request returned is taken as sent after the launch, and the manager shuts down. Note on the margin: `LaunchTime` has a precision of one second, so the send time was 0.733 seconds after the floor of the launch time. The send is always after the launch request has returned, but a clock difference of a second between SQS and EC2 would turn it into a message that is ignored: the manager compares the send time with the `LaunchTime` with no tolerance (`InputLoop.handleTerminate`, `sentTime.isBefore(launchTime)`), as the `manager` delta says ("A message sent at the launch time itself counts as sent after it"). In this run, and in 7.1, the clocks agreed.
