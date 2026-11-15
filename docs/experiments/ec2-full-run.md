# A full run on EC2: one client, one manager, one worker (task 7.3 of `ec2-deployment`)

Date: 2026-11-15. Region `us-east-1`, SDK 2.57.0, image `ocr-base-v2` (`ami-0247297c5341a7583`), manager `t3.small`, worker `t3.medium`, global cap 4 (so the per-manager worker cap is 1): at most 2 instances. Test: `FullRunOnEc2AwsTest` in `local-app`, run with `mvnw.cmd -Paws-tests verify -pl local-app -Dtest=FullRunOnEc2AwsTest`, approved by the student. Account ID and bucket name are left out.

## What the test does

- The client is the product's own `dist/local-app.jar`, run as a process on `samples/input-example.txt` (24 links) with `manager-clients-n 2`, `worker-files-n 12` and `terminate`. Its working folder has a copy of `config/app.properties` with `instances.global.cap=4`; the student's file is not changed.
- The product's client launches the manager without the test's tag, so the safety is P2: before the run the region had no instance, no queue but an empty `dsp-ocr-input`, and nothing under `tasks/`. In a `finally` the test terminates, never stops, every instance with the system's role tag. At the end it reads every instance in both regions, the queues and `tasks/`.
- When the manager is `active`, the test sends a second task, whose input file key does not exist, to the shared input queue (P4).
- After the client exits, the test waits up to 8 minutes for the manager and the worker to reach `terminated` **before** anything of the test ends an instance, and reads from EC2 why each one ended. One that is not terminated in 8 minutes fails the test.
- Hard limit: 20 minutes, then it stops, shows where it is stuck, and the `finally` terminates everything.

## The first run failed, in the test

Run `f1-a175c621` (2026-11-15, 144 seconds) failed at `exactly one worker ... was 0`: the test took the first manager of a listing that includes the terminated instances, and EC2 still listed the managers of 7.1 and 7.2. The product had worked: P4 passed, and the output was the same as the local one. The `finally` then terminated both instances while they were ending, so that run could not say who ended them, and its checks of the end did not run (checked by hand afterwards: nothing was left). Fixed in the test: the manager is the one seen in this run, and the checks of the end run also after a failure.

## The second run (run `f1-a23c11d5`): passed, 170.5 seconds

- **Instances:** manager `i-08802516062a46e37`, worker `i-0d4ee373a3c32531b`. The worker carries the manager's `dsp-ocr:manager-id` (P1). Exactly one worker: by the manager's log `m=2`, `k=0`, free places 3, target 1 (the per-manager cap).
- **P4:** the second task got a done message with `input file not found: <bucket>/tasks/<id>/input.txt` and no summary file. The manager did **not** exit on `AccessDenied`: `LabInstanceProfile` answers a missing key as the credentials file does, so 0020 and 0022 hold on EC2.
- **JARs:** `jars/manager.jar` and `jars/worker.jar` were already in the bucket with the same size and ETag as `dist/`, so the client uploaded nothing (`uploaded the JARs []`).
- **The output:** 24 lines; the same links in the same order as `out/local-integration.html` (the local run of `local-integration`), and **0 lines that differ**: the same texts, and the same error lines (`HTTP 404`, `host not found`, `failed after 3 attempts` for the `barcodesoft.com` links).
- **The worker's log:** `logs/worker-i-0d4ee373a3c32531b.log` has 32 info lines for the 24 links, one for each processing; the extra 8 are the transient errors of the `barcodesoft.com` links (`Stream N cancelled`), which are received 3 times each and then end as `failed after 3 attempts` without a processing. Examples: `line 15: success, download 852 ms, ocr 876 ms`; `line 2: permanent error, download 3564 ms, no ocr`.
- **Who ended the instances:** both reached `terminated` by themselves, before the `finally` of the test did anything: the manager 26 seconds and the worker 34 seconds after the client ended. EC2's reason for both: `StateReason = Client.InstanceInitiatedShutdown`, that is the `shutdown -h now` at the end of user-data (0024), after the log was uploaded. The `finally` found nothing to terminate. The worker's own exit: at 07:23:49.702 its receive failed on a queue that no longer exists, `the worker stops: ... the queues of its manager are gone` (0021), a fraction of a second after the manager deleted its queues.
- **Leftovers:** 0 instances that are not `terminated` in `us-east-1` and in `us-west-2`; no `dsp-ocr-worker-*`, `dsp-ocr-results-*` or `dsp-ocr-response-*` queue; nothing under `tasks/`; `mvnw.cmd -Paws-leftovers verify` passed. In the bucket, as kept for the record: the logs of the run under `logs/`, and the two JARs.

## The times (UTC, from the logs; the client's clock is about a second ahead of AWS)

| Event | Time |
|---|---|
| manager launched (`LaunchTime`) | 07:22:15 |
| manager's process started | 07:22:41.4 (+26 s) |
| manager's startup line, queues created, tags written | 07:22:45.0 (+30 s); seen `active` by the test at 07:22:46.8 |
| scaler decides, worker instance launched | 07:22:46.1, launched 07:22:47 |
| worker's process started | 07:23:10.3 (+23 s) |
| worker ready (`worker started`, 2 OCR engines) | 07:23:13.1 |
| processing, first to last image line | 07:23:16.8 to 07:23:40.5 = 23.8 s for 24 links |
| the task as the manager saw it | started 07:22:45.5, finished 07:23:40.8 = 55 s |
| the client | `new task sent` to `done message received`: 85 s; the HTML is written 3 s later |
| `terminate` sent, manager shut down | 07:23:44.6, 07:23:49.7 |
| manager and worker `terminated` | seen 07:24:13 and 07:24:21 |

Most of the time is the start of the instances (30 s for the manager, 23 s for the worker's process); the OCR of the 24 links is 24 seconds on one worker with 2 threads on a `t3.medium`.

## Meaning

- The product works on EC2 from the client to the end, with the real instance profile, the real image and user-data.
- Every instance ends by itself through user-data, without a call from the test.
- For the measurement (task 8): a first sample on a `t3.medium` with 2 threads: from 0.7 s to 5.3 s of OCR per image (the large images are the slow ones).
