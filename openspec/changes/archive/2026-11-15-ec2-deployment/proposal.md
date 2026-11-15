# Proposal

## Why

Every component has run against the real SQS and S3, and all three together on one computer (`local-integration`), but none has run on EC2: no client launches a manager, no manager launches a worker, and the values that 0007, 0013 and 0021 left for measurement were never measured on an instance. This is item 9 of `docs/roadmap.md`, with everything moved into it by earlier changes.

## What Changes

- The client reads the managers' tags once, and if there is no available manager, counts the system's instances and launches a manager under the global instance cap, or deletes what it created and reports that the system is full or that the launch failed (0002, 0003, 0004, 0020). Before it launches a manager, it uploads `manager.jar` and `worker.jar` to `jars/` if they are missing or different (0009).
- The manager gets its instance ID from the metadata service and its launch time from `LaunchTime`, writes its own tags, and runs the heartbeat thread (0002, 0022); one scaling thread counts the system's instances, computes the target number of workers and launches target − k workers under both caps, every 30 seconds and when a new task was split (0003). Scale-down is not here (item 10). With a separate argument it runs locally, with none of this (0022).
- Every instance is launched with `LabInstanceProfile`, its tags in the launch request, shutdown from inside set to terminate, the credit mode of a t3 instance set by its caller (standard for a manager, unlimited for a worker, task 8.4), from the new machine image `ocr-base-v2` (Java 17, the AWS CLI, `eng.traineddata` of `tessdata`), with user-data that starts exactly with `#!/bin/bash`, downloads the JAR with `aws s3 cp`, runs it with its arguments, and after the process exits uploads its log to S3 and shuts the instance down (0002, 0008, 0009, 0011, 0014, 0024). No credentials in user-data, ever (0011).
- The worker logs one info line per image, with its time (0024).
- The build copies the three JARs to `dist/`, and the client is run as `java -jar dist/local-app.jar …` (0009).
- The client that launches a manager marks it `starting`, with a heartbeat, its capacity and 1 client, so that a second client does not launch another one while it boots (0002, "A manager that is starting").
- With the new source of the launch time, a test on AWS that a `terminate` sent while the instance boots shuts the manager down (0008).
- A check through the product that the credentials of `LabInstanceProfile` behave as the credentials file does, including `NoSuchKey` for a missing key in S3 (P4).
- The measurements moved from `worker-loop` (its P1), on `micro` and `small` (P3): the time per image, and from it the final visibility timeout of the worker queue and its extension interval (0007); the memory of the worker process with its 2 OCR engines, against `nano` (0.5 GB) and `micro` (1 GB), and from it the number of processing threads (0021); the image size limits, 10 MB and 25 million pixels, measured on the student's computer with the test server, not on EC2 (0013, a limitation); and from all of them the worker's instance type (0024). Each value that changes is recorded in its decision, with the measurement in `docs/experiments/`.
- A check of `barcodesoft.com` with `curl` from the student's computer (P5).

### Safety rules of this change (given by the student, no exceptions)

1. Never more than 19 instances; in tests, at most 2 instances at any moment.
2. Every instance that a test launches gets a tag unique to the run, and is terminated, never stopped, also when the test fails.
3. At the end of every run, a leftovers check that no instance with the run's tag is in any state but `terminated`, in both regions (`us-east-1` and `us-west-2`).
4. Shutdown from inside is set to terminate (also 0008).
5. Before every task that launches an instance, apply stops and waits for the student's approval. These tasks are marked **[AWS] [EC2]** in `tasks.md`.

## Decisions and open questions

- Implements: 0002, 0003, 0004, 0006 (the `jars` folder), 0008, 0009, 0011, 0014, 0020, 0021, 0022, and the new 0024.
- Closes in `docs/open-questions.md`: the source and version of `eng.traineddata`; the CPU credit mode (the worker's instance type stays, until the measurement); what user-data does after the worker process exits. After the measurement: "The final visibility timeout value for the worker queue…" (Parameters) and "The worker's instance type" (Worker). The question on `barcodesoft.com` stays open until the check of P5.
- The student's answers to Q1–Q19:
  - Design answers, recorded in `docs/decisions/`:
    - Q1 (b), with `imds` approved: 0022, "The source of the launch time on EC2"; 0009, "The SDK artifact `imds`".
    - Q2, a new option (d): the heartbeat is a time, the client reads it once and a manager is live if the time is within the last 90 seconds; the workers keep the check by change. A change of 0002, "The client's check of the heartbeat".
    - Q3 (c), every state but `terminated`: 0003, "Which instance states are counted".
    - Q4 (a), every 30 seconds: 0003, "The periodic check".
    - Q5, the keys approved, the heartbeat a time, the tags in `RunInstances`: 0002, "The tags".
    - Q8 (a), from the folder of the client's own JAR: 0009, "Uploading the JARs".
    - Q9 (a), Q10 (b), Q12 (standard mode for every t3; the type after the measurement), the log line of Q13, Q14 (c), and Q18's paths, log file and launch details: the new 0024.
    - Q11, in the machine image, `tessdata`: 0014, "The source and version of `eng.traineddata` in the cloud".
    - Q15 (a): 0020, "A full system or a failed manager launch".
    - Q18, all approved: the EC2 client in 0009, one instance per call in 0003, `UnauthorizedOperation` in 0020, the rest in 0024.
    - Q19, the manager (b) and the client (a): 0022, "The manager on a local computer".
  - Process answers, recorded below: Q6 (c) as P1, Q7 (a) as P2, Q13 (b) as P3, Q16 (a) as P4, Q17 (b) as P5.
- The student's answers to Q20 and Q21, two questions that the answers to Q1–Q19 raised:
  - Q21, the student's own option, with `dsp-ocr:capacity` and `dsp-ocr:clients=1` added: the launching client sets the manager `starting`, with a heartbeat of the launch time, and a starting manager has 3 minutes of grace. 0002, "A manager that is starting", with an exception recorded in 0008.
  - Q20: `dist/`, from which the client is run (0009, "Uploading the JARs"); the size limits measured on the computer with the test server, and on EC2 only the time and the memory, a limitation (0013, "Measuring the size limits"); `environment=ec2|local`, default `ec2` (0022); `dsp-ocr:test-run` (P1); a failed log upload still shuts down, and the image built by hand (0024); `imds` in `openspec/config.yaml`. The rest as proposed: `/opt/tessdata` (0014); `logs/<role>-<instance ID>.log`, `time`, the fields of the line per image (0024); size and ETag (0009); the key `dsp-ocr:role` (0003); a heartbeat ahead of the client's clock is live (0002).
- Nothing is open in this change.

### P1. The workers of a test are found by their manager's ID (Q6)

- Context: a test launches the manager with the run's tag (rule 2), but the manager launches its workers.
- Decision: every instance that a test launches has the tag `dsp-ocr:test-run=<run ID>` (rule 2; the key from Q20). The run's tag for the workers is their manager's ID. Every worker carries `dsp-ocr:manager-id` (0002, "The tags"); the test reads the manager ID of the manager it launched, and its leftovers check looks for both the run's tag and that manager ID, in both regions (rule 3).
- Why: the manager ID is a new UUID for every manager (0001), so it is unique to the run, and no product code exists only for tests.
- Options considered and rejected:
  - The manager copies a test tag from its own instance to its workers: product code that exists only for tests.
  - A manager argument with the run ID: an argument of the product that exists only for tests.
  - No worker launched by a manager in the tests: the manager's launching would not be tested on AWS.
- Consequences: the leftovers check needs the manager ID; if the manager dies before it tags itself, the test has no manager ID, and its workers cannot exist yet, since the manager launches them only after it tags itself.

### P2. The tests on EC2 use the system's queues and bucket (Q7)

- Context: the rule of this project's design is a name prefix unique to each run; on EC2 the manager uses the fixed prefix `dsp-ocr` (0001) and the bucket of the settings. P2 of `local-integration` met the same conflict.
- Decision: as P2 of `local-integration`, these are runs of the product with the system's names. Before each run, a check that `dsp-ocr-input` is empty and that no instance of the system exists in any state but `terminated`; after it, a check that no `dsp-ocr-worker-*`, `dsp-ocr-results-*` or `dsp-ocr-response-*` queue and no object under `tasks/` is left. The instances carry the run's tag (rule 2, P1).
- Why: exactly what the examiner runs, with no argument for tests.
- Options considered and rejected:
  - A queue prefix argument for the manager and the worker: changes 0001, where the prefix is a constant and not a setting.
- Consequences: the checks before and after are part of each EC2 task; a leftover is deleted only with the student's approval.

### P3. The measurement is made with the real worker (Q13)

- Context: 0007, 0013 and 0021 left values to a measurement on the chosen instance type, and the type is chosen by the measurement (0024).
- Decision: the real worker on EC2, with the info line per image and its time (0024), and its log uploaded to S3 after it exits (0024). Measured on `micro` and then on `small`, one instance at a time, each with the run's tag. The memory measured on `micro` is compared with the 0.5 GB of `nano` (0021) without running on `nano`.
- Why: the measurement is of the code that runs in the product, and the log line stays useful after it.
- Options considered and rejected:
  - A spike in `spikes/` that uses the worker's OCR classes: no change to the product, but not the worker's own threads and downloads.
  - Reading the results by the console output or by SSH: SSH needs a key pair and an open port (0024 has neither).
- Answered in Q20: the peak memory by `/usr/bin/time -v` around `java`, in the log of the instance (0024); on EC2 only the time per image and the memory, with the links of the sample; the size limits on the student's computer, with the test server of the worker's tests (0013, "Measuring the size limits").
- Consequences: the results go to `docs/experiments/ec2-measurement.md`. The size limits are not measured on the instance type that runs the worker; this is a limitation, recorded in 0013.

### P4. `LabInstanceProfile` is checked through the product (Q16)

- Context: without `s3:ListBucket`, S3 answers a missing key with `AccessDenied`, not `NoSuchKey`; 0020 makes `AccessDenied` a permanent access failure, which would stop the manager instead of ending the task with `input file not found` (0022). It was checked with the credentials file only (0020, "Consequences").
- Decision: a manager on EC2 gets one task whose input file key does not exist, and the client must get a done message with `input file not found`; and one normal task. If `AccessDenied` appears, apply stops and asks the student.
- Why: it checks the exact path that depends on the code, with the real components and the real profile.
- Options considered and rejected:
  - A spike that runs the calls of the AWS tests of `common` with the instance profile: more calls checked, but code that is not the product.
- Consequences: the result is recorded in `docs/experiments/aws-environment-test.md`.

### P5. `barcodesoft.com` is checked with `curl` first (Q17)

- Context: the open question on `barcodesoft.com` and HTTP/2 (`docs/open-questions.md`, Worker).
- Decision: a check with `curl` from the student's computer, over HTTP/2 and over HTTP/1.1, recorded in `docs/experiments/`; then the student decides between leaving it, HTTP/1.1 in the worker, and a permanent error.
- Why: cheap, with no change to the product, and it shows whether HTTP/1.1 changes anything before code is changed.
- Options considered and rejected: deciding with no check.
- Consequences: the question stays open in `docs/open-questions.md` until the decision.

## Capabilities

### New Capabilities

- `instance-management`: launching instances (profile, tags at launch, shutdown behavior, credit mode, user-data, machine image), counting the system's instances against the global instance cap, the client's check for an available manager, the manager's tags and heartbeat, and the manager's launching of workers (scale-up only). Planned in `docs/roadmap.md`.

### Modified Capabilities

- `manager`: the launch time on EC2 is the `LaunchTime` of its instance (0022).
- `local-application`: the client checks for an available manager, uploads the JARs and launches one, or cleans up and reports that the system is full or that the launch failed (0002, 0003, 0009, 0020).
- `storage-layout`: the `jars` folder and its keys (0006, 0009, 0024).
- `system-settings`: the command lines in user-data, with no `credentials` argument, and the manager's local argument (0009, 0011, 0014, 0022).
- `worker`: one log line per image (0024).
- `build-and-packaging`: the three JARs copied to `dist/` (0009).
- After the measurement, the values that change go into `worker` and `message-protocol`.

## Impact

- Code: `common` (an EC2 client, counting, launching, user-data, tags, EC2's access code), `local-app` (the check, the JAR upload and the launch in `TaskRun`), `manager` (instance ID and launch time, tags, heartbeat thread, scaling thread, the local argument), `worker` (the line per image; what the measurement or P5 changes); the build (`dist/`) and `.gitignore`.
- Dependencies: the SDK artifacts `ec2` and `imds`, version 2.57.0 from the BOM (0009).
- AWS: EC2 for the first time, under the safety rules above; S3 (`jars/`, the logs), SQS as before; the machine image `ocr-base-v2` (0024).
- Documents: `docs/decisions/` (0002, 0003, 0008, 0009, 0013, 0014, 0020, 0021, 0022, 0024), `openspec/config.yaml` (`imds`), `docs/experiments/` (the image, the measurement, the checks on EC2, `barcodesoft.com`), `docs/open-questions.md`, `docs/roadmap.md`, `docs/architecture.md`.

## Out of scope

- Scale-down with hysteresis; shutdown with no clients; the "marked for shutdown" tag written by the client and read by the manager; the manager terminating its workers and itself; recovery from a manager crash; the worker's watch on its manager's heartbeat; the client's safety net (item 10, `scaling-and-lifecycle`). Also the question "Allow tags in instance metadata" (Manager), which belongs to reading "marked for shutdown".
- The cleanup script (item 11), including the new `logs` folder. The tests' own cleanup, by the run's tag and the manager ID, is in scope (rules 2 and 3, P1).
- Two clients on EC2, two and three managers in parallel, and the run with timing for the README (item 12).
- "How quickly a tag update becomes visible to everyone" (Verify in the lab).
- Two regions (0009: one region); the leftovers check covers both regions only as a safety net (rule 3).
- Repeating `local-integration` as it was: the client now always uses EC2 (0022).
