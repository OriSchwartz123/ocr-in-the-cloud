# A real run of the product on the sample input, as the examiner runs it

Date: 2026-11-15 (times below are UTC; the client's own log is two hours ahead). Region `us-east-1`, SDK 2.57.0. Part of the change `cleanup-script`: this run comes before the first cleanup of the real system.

## The run

- Command, from the root of the repository, with the JARs of `dist/` built by `mvnw.cmd clean verify`:
  `java -jar dist/local-app.jar samples/input-example.txt samples/output-sample.html 1 5 terminate`
- Before it (read only): no instance of the system in `us-east-1` or in `us-west-2`; the shared input queue `dsp-ocr-input` existed, with 0 messages; the bucket had `jars/` (2 objects) and `logs/` (20 objects) from earlier runs.
- Exit status of the client: 0.
- **Total time: 1 minute 45.3 seconds** (`time` of the command; 13:23:47Z to 13:25:33Z). Of it, 42 seconds before the manager was launched: the client uploaded `manager.jar` and `worker.jar` (about 107 MB) because the JARs of `dist/` differed from those in S3, and this is paid once per new version (0009). From the launch of the manager to the done message: 56 seconds.

| Parameter | Value |
|---|---|
| `manager-clients-n` (n of clients) | 1 |
| `worker-files-n` (n of the task, files per worker) | 5 |
| Lines in the input file | 24 |
| Machine image (AMI) | `ocr-base-v2`, `ami-0247297c5341a7583` |
| Manager instance type | `t3.small` (credit mode standard) |
| Worker instance type | `t3.small` (credit mode unlimited) |
| Global instance cap | 9 |
| Instances launched | 6: one manager and 5 workers |
| Most instances at one moment | 6 (the cap is 9; the limit of the account is below 20) |

## The timeline

| Time (UTC) | What |
|---|---|
| 13:23:47 | the client starts |
| 13:24:30 | the JARs are uploaded to `jars/` |
| 13:24:32 | the client launches the manager `i-01d5273a29b44fbe8` and sends the new task |
| 13:24:51 | the manager's process starts (its log; it reports its launch time as 13:24:32) |
| 13:24:56 | the manager receives the task: 24 image tasks sent to its worker queue |
| 13:24:57 | the first scaling round: 24 messages, m = ceil(24 / 5) = 5, k = 0, free places 8, target 5: launches 5 workers |
| 13:24:58 to 13:25:05 | the 5 workers are launched, one call each, 1.5 to 2 seconds apart (the instance launch times of EC2: 13:24:58, 13:25:00, 13:25:02, 13:25:03, 13:25:05) |
| 13:25:20 | the first worker's process starts, 22 seconds after its instance was launched (the log's first line) |
| 13:25:23 to 13:25:28 | the other four workers' processes start |
| 13:25:20 to 13:25:28 | all 24 images are processed, by two workers only (below) |
| 13:25:28 | the manager has every result and sends the done message; the client receives it |
| 13:25:31 | the client has written `samples/output-sample.html` |
| 13:25:32 | the client sends `terminate` and marks 1 manager for shutdown; the manager starts its shutdown |
| 13:25:33 | the manager terminates its 5 workers (its log) |
| 13:25:38 | the manager's queues are deleted and its process ends; its instance terminates itself (user-data) |

## How many workers worked

- 5 workers were launched, as the formula gives for 24 lines and n = 5. **Only two of them processed images:** `i-0fe6faed7105bc88f` processed 18 and `i-0e54d0f2466de10c4` processed 6. The other three (`i-0b87745b0e8e1b51a`, `i-0ecaf6e42fae478f0`, `i-0495fa219741c774d`) started their processes at 13:25:23 to 13:25:28, found the queue empty or nearly empty, and were terminated by the manager at 13:25:33 with no image.
- Why: the instance of a worker takes about 22 to 28 seconds from its launch to the start of its process, and the images then took 8 seconds in all (27 ms to 893 ms of OCR for the images that have text; the failures end in under 250 ms). The first two workers had finished the task before the other three were ready. The formula of 0003 counts the messages at the moment of the decision, not the time that the boot takes; for a task this small the extra workers are cost without work. This is what the README's question "Are all workers working hard?" asks, and the honest answer for the sample file with n = 5 is: no, three of five did not.
- The workers' own log lines are in `final-run/`.

## The result

- The output file has 24 entries, one per link of the input file. It differs from `out/local-integration.html` (the local run of `local-integration`) in 4 lines only, the 4 links of `barcodesoft.com`, which now end `HTTP 404` and not `failed after 3 attempts`, as the fix of 0013 intends (`ec2-deployment`, task 9.2). Every other line, text included, is equal.
- The failed images (12 of 24) are the links that no longer exist or are not images, as in the earlier runs, and are shown with the link and the short description, as the assignment asks.

## After the run

- Every instance of the run is `terminated`: the manager `i-01d5273a29b44fbe8` and the 5 workers, read from EC2 about a minute after the client exited (the six instances above; the list is `Instances.withTag(ROLE, …, includeTerminated)`). No instance of the system in `us-west-2`.
- The logs of the manager and of the five workers were downloaded from S3, `logs/<role>-<instance ID>.log`, to `docs/experiments/final-run/`. The five workers ended with the error line "the queues of its manager are gone" at 13:25:38: this is how a worker ends when its manager deletes the queues (0021), after the manager terminated it at 13:25:33 and before EC2 had stopped the process.
- Not yet done: the cleanup of the real system (task 4.3). The shared input queue, `jars/` and `logs/` are still there.

## Files

- `final-run/manager-i-01d5273a29b44fbe8.log`
- `final-run/worker-i-0fe6faed7105bc88f.log`, `worker-i-0e54d0f2466de10c4.log`, `worker-i-0b87745b0e8e1b51a.log`, `worker-i-0ecaf6e42fae478f0.log`, `worker-i-0495fa219741c774d.log`
- The output: `samples/output-sample.html` (submitted, the student's decision).
