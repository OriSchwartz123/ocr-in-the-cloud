# Three clients at the same time, three managers (the demonstration of 0015)

Date: 2026-11-15 (times below are UTC). Region `us-east-1`, SDK 2.57.0, image `ocr-base-v2` (`ami-0247297c5341a7583`). The recipe is in the README, section 6.3, and in `docs/roadmap.md`, item 12. The run was made by the student; this record was written afterwards from the logs of the instances, downloaded from S3 before the cleanup script ran, and from a read of EC2 in both regions.

## The run

- Three clients, started by the student at the same time (all three began within 6 seconds, by the student's report; the clients' own logs were not kept), each on `samples/input-example.txt` (24 lines) with `manager-clients-n` = 1, `worker-files-n` = 25 and no `terminate`.
- **A mistake in the run, and what it gives:** all three clients were given the same output file, `out/three-a.html`, so the three wrote to one file, a few seconds apart, and the file holds the output of the one that wrote last. The outputs of the other two were not kept. All three clients ended successfully (the student's report): each received its done message and wrote its output.
- Settings: global cap 9, manager and worker `t3.small` (a manager in credit mode standard, a worker in unlimited, 0024).
- The logs are in `three-managers/`: `manager-<instance ID>.log` and `worker-<instance ID>.log`, downloaded from `logs/` of the bucket, unchanged, before the cleanup script (their lines name the account and the bucket, as the logs of `final-run/` do).

## 1. How many managers and workers, and when

Yes: **3 managers, each with exactly one worker, 6 instances.**

| Instance | Role | Launched (`LaunchTime`) | Process started | Worker ready (2 engines) |
|---|---|---|---|---|
| `i-0727e6103345dcfa9` | manager 1 | 16:59:09 | 16:59:32 (settings line) | |
| `i-0d73eaa5f2699a25a` | manager 2 | 16:59:25 | 16:59:46.5 | |
| `i-0f4fa70d8df1db689` | manager 3 | 16:59:26 | 16:59:47.9 | |
| `i-0e63e2c60e3b9b648` | worker of manager 1 | 16:59:51 | 17:00:12.0 | 17:00:14.7 |
| `i-003dbf1fad43ba322` | worker of manager 2 | 16:59:52 | 17:00:12.2 | 17:00:16.9 |
| `i-0d88843cd586e61da` | worker of manager 3 | 16:59:55 | 17:00:26.2 | 17:00:28.9 |

- Each manager's log has the same scaling line: `24 message(s), m=1, k=0, … target=1: launching 1 worker(s)`, with m = ceil(24 / 25) = 1 (0003). The `free places` in the three lines are 6, 6 and 4: the third manager counted 5 instances (3 managers and 2 workers) against the cap of 9.
- Each worker carries the `dsp-ocr:manager-id` of its own manager (EC2 tags), and each worker's log names the worker queue of that manager only.
- The three launches of managers are 16 seconds apart at most (16:59:09 to 16:59:26): the three clients read the tags before any manager was launched, and then each uploaded the JARs (below) and launched its own.

## Why three managers: the clients read the tags at the same moment

This is the scenario of "two clients that read the tags at the same moment, before either has launched" in the README, section 6.1, **not** the scenario of a full manager (0002):

- The clients started within 6 seconds of each other (the student's report). Each one read the tags of the managers **before anyone had launched a manager**, so each found none and decided to launch its own.
- All three uploaded `manager.jar` and `worker.jar` to `jars/` in parallel, as the client does when no manager is available (0009). The three launches came after that, 16 seconds apart at most (`LaunchTime` above).
- So the three managers are not the result of `manager-clients-n` = 1 making a manager full. They are the result of the reads that came before the first launch. A client that read after the first launch would have seen a manager `starting` with 1 client and capacity 1, which is full, and launched its own by the rule of 0002; this run did not test that case.
- No race harmed anything: the three managers read one shared input queue, and each took one task (below). Nothing was launched past the cap: the most instances at one moment was 6 (item 3).

## 2. Which manager handled which task

| Task ID (the client's) | Manager | Started | Finished | Duration | Worker |
|---|---|---|---|---|---|
| `46df63e7-fe2f-4563-9e69-37c789966fac` | `i-0727e6103345dcfa9` | 16:59:47.4 | 17:00:22.0 | 34.6 s | `i-0e63e2c60e3b9b648` (24 image lines) |
| `1e96acb4-2f9a-4f3f-ad9e-8a8a7030b395` | `i-0d73eaa5f2699a25a` | 16:59:50.4 | 17:00:23.8 | 33.4 s | `i-003dbf1fad43ba322` (24 image lines) |
| `0700adfb-ab1b-4aeb-aa27-39eeb9cc6dde` | `i-0f4fa70d8df1db689` | 16:59:53.5 | 17:00:36.7 | 43.2 s | `i-0d88843cd586e61da` (24 image lines) |

- Each manager took exactly one task, each task was handled by exactly one manager, and each of the three workers processed all 24 lines of its manager's task (the line per image of the worker's log, 24 in each).
- Each manager's log has `task <ID> started: 24 image task(s) to send` once and `task <ID> finished` once; no task was received by two managers.
- The line `started` of the manager is the time that the manager received the task and began to split it; the times are of the manager's clock, which is the AWS clock.

## 3. The most instances at one moment

**6**: the 3 managers and the 3 workers. This is computed from `LaunchTime` of EC2 and from the times of termination in the logs, not from a poll of the count during the run: the last instance was launched at 16:59:55, and the first one ended at 17:05:49, so between these two times all 6 were alive, and no instance was ever launched beyond them (EC2 lists exactly these 6 instances of the system, see item 6). The cap is 9 and the limit of the account is below 20 (`docs/aws-academy-constraints.md`).

## 4. The outputs

- `out/three-a.html` (written by the three clients, one after the other) is **byte-identical** to `samples/output-sample.html` (`cmp`: no difference; 4,986 bytes each). That file is the output of the real run on the sample file of `final-run.md`, so the output of the last client to write equals the output of a run with one client, one manager and five workers.
- The three clients wrote the same file a few seconds apart, and the file that is left is **complete**, not a mix and not half-written. This is the check of 0019 in a real situation: the HTML is written to a temporary file in the folder of the output and renamed to `outputFileName` when it is complete, replacing the existing file, so a reader of the file sees the one output or the other, never a part of one.
- **What this does not show:** the outputs of the other two clients were overwritten, so they were not compared; that they are equal to each other is not checked from files. What shows that their tasks were right is that each of their managers finished its task with 24 results from its worker, and that each of the three clients received its done message and ended successfully (the student's report). The three tasks were the same input file, so the same output is expected.

## 5. When each manager shut down, and why

No client gave `terminate`, so every manager shut down by the second trigger of 0008, **no clients for 5 minutes**, found in its heartbeat round (every 30 seconds), and then followed the one procedure of 0008:

| Manager | The shutdown began | Its log says | Its workers terminated | Its process ended |
|---|---|---|---|---|
| `i-0727e6103345dcfa9` | 17:05:49.1 | `no clients for 327 seconds (the limit is 300)` | 17:05:49.8 (`i-0e63e2c60e3b9b648`) | 17:05:54.9 |
| `i-0d73eaa5f2699a25a` | 17:05:53.7 | `no clients for 329 seconds (the limit is 300)` | 17:05:54.5 (`i-003dbf1fad43ba322`) | 17:05:59.6 |
| `i-0f4fa70d8df1db689` | 17:05:56.9 | `no clients for 320 seconds (the limit is 300)` | 17:05:57.6 (`i-0d88843cd586e61da`) | 17:06:02.8 |

- 320 to 329 seconds after the last task of each: between 300 and 330, as 0008 says for a check every 30 seconds; the same as E4 (329 seconds, `docs/experiments/ec2-lifecycle.md`).
- The three managers do not shut down at the same time, since each counts from the end of its own task (17:00:22, 17:00:23.8, 17:00:36.7).
- EC2's reason for each instance: the managers `Client.InstanceInitiatedShutdown` (user-data's `shutdown -h now` after the log was uploaded, 0024), the workers `Client.UserInitiatedShutdown` (the manager's `TerminateInstances`), with the times of termination of the workers 17:05:49, 17:05:54 and 17:05:57 GMT, which are the times of the calls in the managers' logs.
- Each worker's log ends with `the worker stops: … the queues of its manager are gone` (0021), at the moment that its manager deleted the two queues: 17:05:54.9, 17:05:59.6 and 17:06:02.8.
- The log of manager 2 has `scaling: a round was cut short by the shutdown (AbortedException)` as information: the scaling thread was in a call to EC2 when the shutdown closed it (the fix of `ec2-lifecycle.md`, E4, works).

## 6. Instances that are not `terminated`

Read from EC2 on 2026-11-15, about 17:11, with a read-only program (a throwaway, not in the repository) in both regions:

- `us-east-1`: 6 instances of the system (tag key `dsp-ocr:role`), **all `terminated`**; and **no instance of any kind** that is not `terminated`.
- `us-west-2`: no instance of the system, and no instance that is not `terminated`.
- The cleanup script was **not** run before this record (it deletes `logs/`, and the logs had to be downloaded first). So what is still in AWS, not read here: `dsp-ocr-input`, `jars/` and `logs/`. The cleanup script is run after this record, by the student.

## What this shows, and what it does not

- Shows: three clients, started at the same time, give three managers with one worker each, 6 instances under the cap of 9, and every task is finished by one manager; the managers shut down by themselves 5 minutes after their last task; all instances end `terminated` with nothing left running.
- Shows: the output file is whole when three clients write to it at nearly the same time (0019).
- Does not show: three managers with workers competing for the cap (the recipe with n = 1, in which the third manager may wait or the system be full, 0003, "Why"); one manager serving several clients; a `terminate` with several managers; the timing is of this run only.
- A reading of the clock: the 6-second spread of the clients' start is the student's report, and the logs of the clients were not kept.
