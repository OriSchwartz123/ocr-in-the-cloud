# Design

## Context

- See `proposal.md` for the why and the scope. Every answer is recorded: in `docs/decisions/` (0002, 0003, 0008, 0009, 0013, 0014, 0020, 0021, 0022, 0024) and as P1–P5 of the proposal. Nothing is open.
- What exists: `common` creates SQS and S3 clients with one source of credentials and `RetryMode.STANDARD` (`AwsClients`, 0009, 0020); the manager has `LaunchTime` with one source, the start of the process (0022); the client's `TaskRun` marks the place of the manager check, after the response queue is created and before the new task is sent; `Settings` has `ami.id`, both instance types, and the global instance cap (4 to 19) with the per-manager worker cap = cap − 3 (0003); `Settings.toMap` turns the settings back into arguments (0011); each module's shaded JAR is built into its own `target/` folder.
- What is new: no code calls EC2 or the metadata service yet. The SDK artifacts `ec2` and `imds` are dependencies of no module.
- `code-examples/` launches with `RunInstances` and then tags with `CreateTags`, hard-codes `M4_LARGE`, a region and the key pair `vockey`. The hard-coded values are not copied (CLAUDE.md). The tags go into `RunInstances` itself, which differs from the example (0002, "The tags").

## Goals / Non-Goals

**Goals:**

- The EC2 part of the client and of the manager, testable locally against a fake EC2, as `FakeSqs` and `FakeS3` already are.
- Every launch goes through one place in `common` that counts, checks the cap and builds the request, so that the safety rules have one implementation to test.
- On AWS: the machine image, a manager launched by the client, a worker launched by the manager, the launch time on EC2, the instance profile through the product, and the measurement, each under the safety rules of the proposal.

**Non-Goals:**

- Everything in "Out of scope" of the proposal (item 10 and later).

## Decisions

### D1. One EC2 class in `common`, behind the same seams as SQS and S3

- `AwsClients.ec2(settings, source)`: the region of the settings, the component's one source, `RetryMode.STANDARD` (0009, "The EC2 client").
- A class `Instances` (name fixed in apply) wraps the calls of the system: describe the system's instances (the tag key `dsp-ocr:role`, 0003) by state, launch one instance, write tags on one instance, read the `LaunchTime` of one instance. It holds no state, so it is shared by threads, like `Queues` and `Storage`.
- A `FakeEc2` in the test code of `common`, with its own test, like `FakeSqsTest`.
- `AwsErrors.isPermanentAccessFailure` gets `UnauthorizedOperation` (0020).
- Alternatives: calling `Ec2Client` directly from the client and the manager — two copies of the launch request, and no single place to test the cap and the shutdown behavior.

### D2. The launcher: count, check, launch (0002, 0003, 0008, 0009, 0024)

- One method launches one instance of a role: it counts the instances with `dsp-ocr:role` in every state except `terminated` (0003), refuses if the count is at the cap, and otherwise sends one `RunInstances` with `minCount` = `maxCount` = 1, `LabInstanceProfile`, `instanceInitiatedShutdownBehavior=terminate`, the machine image and instance type of the settings, no key pair, the tags in `TagSpecifications`, the user-data (D3), and, for a t3 type only, `CreditSpecification` standard.
- The tags of a launch are given by its caller: the manager gives a worker's (`dsp-ocr:role=worker`, `dsp-ocr:manager-id`, `Name`); the client gives a manager's, with the values of "A manager that is starting" (0002): `dsp-ocr:status=starting`, `dsp-ocr:heartbeat` with the client's clock at the launch, `dsp-ocr:capacity` and `dsp-ocr:clients=1`.
- A hard guard independent of the settings: the method never launches when the count is 19 or more, even if a bug produced a larger cap. `Settings` already rejects a cap above 19; the guard is a second line, because 20 instances deactivate the account.
- A parameter for extra tags, which only tests pass (D9).
- Alternatives: one call with `maxCount` = target − k (rejected in 0003); a check of the cap only in `Settings` (one line of defence against a bug that would deactivate the account).

### D3. user-data (0009, 0011, 0014, 0024)

- Built in `common` by one function per role, from the settings and the role's own arguments, as text that starts exactly with `#!/bin/bash\n`, then base64-encoded.
- The steps: create `/opt/dsp-ocr/` and `/var/log/dsp-ocr/`; `aws s3 cp s3://<bucket>/jars/<role>.jar /opt/dsp-ocr/`; run `java -jar /opt/dsp-ocr/<role>.jar <arguments>` with its output in `/var/log/dsp-ocr/<role>.log`; after it exits, with any status, read the instance ID with `curl` (an IMDSv2 token, then `/latest/meta-data/instance-id`), `aws s3 cp` the log to `logs/<role>-<instance ID>.log`, and `shutdown -h now`. The script does not stop on a failed command (no `set -e`), so a failed download, a failed `curl` or a failed upload still reaches the shutdown (0024).
- For the measurement only (D11), the `java` command runs under `/usr/bin/time -v`, so that its peak memory is in the log when it exits. A parameter of the worker's builder that only the measurement test passes.
- The arguments are `Settings.toMap` as `key=value`, plus the manager's `manager.clients.n` and `worker.files.n` (0004), or the worker's `ocr.tessdata=/opt/tessdata`, `queue.worker`, `queue.results` (0011, 0014). Never `credentials` (0009), and never `environment` (0022). No quoting is needed: every value passed the character rule of the settings (0011).
- A test decodes the base64 and checks the first bytes, the absence of `credentials=`, of `environment=` and of anything that looks like a key, the full command line, the absence of `set -e`, and that the shutdown is the last command.
- Alternatives: a `systemd` unit instead of a script — survives a reboot, but an instance is never rebooted by the system (0008), and it is one more file in the image.

### D4. The client's check and launch (0002, 0003, 0020)

- In `TaskRun`, after the response queue is created and before the new task is sent (0020): read the managers by tag once. A manager is available if it is `running`, its `dsp-ocr:status` is `active` or `starting`, its `dsp-ocr:heartbeat` is live, and `dsp-ocr:clients` < `dsp-ocr:capacity`. Live: within the last 90 seconds of the computer's clock, within the last 3 minutes for `starting`, or ahead of the clock (0002).
- If none is available: upload the JARs (D5), then launch a manager through D2. On a full cap or a failed launch: delete the task folder and the response queue, print the message of 0003, send `terminate` if given, exit with status 1 (0020).
- The judgement of one manager is a pure function of its tags and the client's clock, tested on its own with a test clock.
- Every EC2 call is a step of 0020: a failure after the SDK's retries is a failed step; expired credentials and a permanent access failure, now with `UnauthorizedOperation`, stop the client as for SQS and S3.
- Two clients at the same moment may both launch a manager: the assignment allows assuming no races between clients (assignment p. 8), and 0015 allows several managers.

### D5. Uploading the JARs (0009)

- The folder of the client's own JAR is the folder of the code source of its main class; run as `java -jar dist/local-app.jar`, it is `dist/` (D6).
- For each of `manager.jar` and `worker.jar`: `HeadObject` on `jars/<name>`; upload if the object is missing, or its size or its ETag differs from the size and the MD5 of the local file (0009). A missing local file is a failed step of 0020, before anything is launched.
- In the local tests the classes do not run from a JAR, so the folder is a parameter that tests give.

### D6. The JARs in `dist/` (0009)

- Each of the three modules copies its shaded JAR to `dist/` at the root of the repository, in the `package` phase, after the shade plugin, with the `copy-resources` goal of `maven-resources-plugin`, which every Maven build already uses. `dist/` is added to `.gitignore`.
- The JARs in `target/` stay as they are, so every command that uses them still works.
- Alternatives: the shade plugin's `outputFile` (the JAR in `target/` would then be the one without dependencies); `maven-antrun-plugin` (a new plugin, against the short list of 0011); a script after the build (a step to remember).

### D7. The manager's identity, tags and heartbeat (0002, 0008, 0022)

- With `environment=ec2` (the default), at startup, after its queues are created: the instance ID from `Ec2MetadataClient` (IMDSv2), then `DescribeInstances` for it, whose `LaunchTime` becomes the source behind the existing `LaunchTime` interface (0022). Then one `CreateTags` with `dsp-ocr:manager-id`, `dsp-ocr:clients=0`, `dsp-ocr:capacity`, `dsp-ocr:status=active` and `dsp-ocr:heartbeat`, which overwrites the values of `starting` (0002).
- A failure in these steps is a failure during startup, which exits with status 1 (0022, "Failed calls"), and after the exit user-data keeps the log and terminates the instance (0024).
- `dsp-ocr:clients` is written when a task becomes active and when it ends, in the task's job, after the change in `Tasks`. A failed write is logged; the next heartbeat round writes the number again with the heartbeat, in the same `CreateTags`.
- The heartbeat thread: a single-thread scheduler, every 30 seconds, one `CreateTags` with the time of the manager's clock and the current number of clients. Its task catches every exception and error, as the extender does (0021), because an exception would cancel every later run. A failure that will not change stops the manager through `ManagerStop` (0022).
- The manager never writes "marked for shutdown" (0008); that key is item 10.
- With `environment=local`, none of this runs, no call is made to EC2 or to the metadata service, and `LaunchTime` stays the start of the process (0022).

### D8. The manager's scaling thread (0003)

- One single-thread scheduler runs the computation every 30 seconds; a job that has sent the last image tasks of a new task asks it to run now, through the same executor, so the computations never overlap.
- m from `ApproximateNumberOfMessages` + `ApproximateNumberOfMessagesNotVisible` of its worker queue; k from the count of instances with `dsp-ocr:role=worker` and its `dsp-ocr:manager-id`, in every state except `terminated`; free slots from the count of all the system's instances; target and the launches by the spec. Each launch through D2, so each counts again.
- A worker launch that fails: logged, the manager goes on, the next round tries again (0003). A failure that will not change stops the manager (0022).
- Like the heartbeat task, the scaling task catches everything and logs it.
- Scale-down: not here (item 10).

### D9. The tests against AWS, and the safety rules (rules 1–5 of the proposal, P1, P2)

- The tests that call EC2 are in the `-Paws-tests` profile, and each launching test is its own task in `tasks.md`, marked **[AWS] [EC2]**: apply stops before it for the student's approval (rule 5).
- Every test run has a run ID (`AwsTestRun`). Every instance a test launches gets `dsp-ocr:test-run=<run ID>` in its launch request, through the launcher's parameter for extra tags (rule 2, P1). Its workers are found by the manager ID (P1).
- Before a test launches: the checks of P2 (`dsp-ocr-input` empty, no instance of the system), and a count of every instance in the region that is not `terminated`, with any tag: the test refuses to start if its launches could make more than 2 instances of its own (rule 1), or more than 19 in total. The tests run with a global instance cap of 4, the smallest that `Settings` allows, so a manager has a per-manager worker cap of 1: one manager and one worker, 2 instances.
- Every test terminates what it launched in a `finally`, with `TerminateInstances` and never `StopInstances`, by the run's tag and by the manager ID, and waits until the instances are `terminated`.
- At the end of every run, a leftovers check in `us-east-1` and `us-west-2` that no instance with the run's tag or with the run's manager ID is in any state but `terminated` (rule 3). `AwsLeftoversCheck` gets an EC2 part. After it, the checks of P2 on the queues and on `tasks/`. The logs of the run in `logs/` are kept for the record, and listed.

### D10. The machine image `ocr-base-v2` (0014, 0024)

- Built by hand in the console, from one instance with the run's tag: Ubuntu 26.04 LTS x86_64, `openjdk-17-jre-headless`, the AWS CLI, `eng.traineddata` of `tessdata` in `/opt/tessdata`, and the package `time`. Each step and command is recorded in `docs/experiments/ocr-base-v2.md`, then the image is created and the instance terminated.
- Checked on the instance before the image: `java -version` is 17, `aws --version` works and `aws s3 ls s3://<bucket>/` works with the instance profile, `/opt/tessdata/eng.traineddata` is there, and `/usr/bin/time -v true` works.

### D11. The measurement (P3; 0007, 0013, 0021, 0024)

- On EC2: the real worker JAR, on `micro` and then on `small`, one instance at a time, each launched by the test with the run's tag and under `/usr/bin/time -v` (D3). The worker takes any queue URLs (0011), so, unlike the runs with a manager (P2), the measurement uses a worker queue and a results queue with the test's prefix, filled with the image tasks of the sample's links (several rounds). The time per image from the line per image, and the peak memory from `time -v`, both from the log in S3 after the test deletes the queues and the worker exits (0021, 0024).
- On the student's computer: the size limits, with the worker's `TestServer` serving generated images at 10 MB and at 25 million pixels, and the memory and time of the worker's image processing for each, against the sample's images on the same computer (0013, "Measuring the size limits"). A test class that runs only on request, like the AWS tests.
- The record in `docs/experiments/ec2-measurement.md`: the type, the credit mode, the version of `eng.traineddata`, the times of download and of OCR, the peak memory with 2 engines against 0.5 GB and 1 GB, the local results at the limits, and the limitation of 0013. The student then decides the values (task 8.4).

### D12. The instance profile through the product (P4)

- On the first full run on EC2 (task 7.3), the test also sends a new task whose input file key does not exist. Its client must get a done message with `input file not found` (0022). If the manager exits on `AccessDenied` instead, apply stops and asks the student (P4).

## Failure cases

- An instance that dies: a worker's message returns by its visibility timeout (0007); the manager's k drops, and its next round launches a replacement (0003). A manager that dies: its task messages return to the shared input queue (0008); its terminated instance is no longer counted. A manager whose process exits: user-data keeps its log and terminates its instance (0024), so it is not counted; its heartbeat stops, and after 90 seconds no client calls it available (0002).
- A manager that is booting: `starting`, available for up to 3 minutes (0002). If its process never starts (a missing JAR, a broken image), a client in that window sends its task and waits for its safety net (item 10), and after 3 minutes clients launch another manager; the instance itself stays until the cleanup, or until user-data reaches its shutdown.
- An instance that stalls: a worker's 5-minute limit per message (0021); a manager whose heartbeat thread runs while its work stalls is not detected by the heartbeat, a known limit of 0002 ("one can only reduce the error"). A process that hangs without exiting keeps its instance (0024, "Consequences").
- Broken communication with EC2: every EC2 call has the SDK's retries (0020); after them, the client fails the step (0020), the manager logs and retries at its next round (0003, 0022), and a failure that will not change stops the manager (0022).
- An instance whose user-data never runs (a bad first line): it never shuts itself down, and holds a slot. The tests check the first bytes (D3), and the tests' leftovers check terminates such an instance. In the product the cleanup script terminates it (item 11).

## Scalability and threads

- The client: no new thread; a few EC2 calls per run (one describe, at most one count, two `HeadObject`, and one launch). With very many clients these calls hit the EC2 API rate limit, a consequence 0002 already accepts.
- The manager: two more threads, the heartbeat and the scaling (0002, 0003). EC2 calls per manager: one `CreateTags` every 30 seconds, two counts per round of the scaling, and one count and one launch per worker launched. The number of workers is bounded by the per-manager worker cap and the global instance cap (0003), never by the input.
- The worker: no new thread. Its number of processing threads may change after the measurement (0021).

## Risks / Trade-offs

- [An instance left running costs budget, and 20 deactivate the account] → the hard guard of D2, the cap of 4 and the pre-launch count in the tests, termination in `finally`, the leftovers check in both regions, a stop for approval before every launching task, and user-data that terminates the instance after every exit.
- [The client compares its clock with the manager's] → 90 seconds of margin, 3 minutes while starting (0002); a computer with a wrong clock is a known consequence there.
- [The launch time has a precision of one second] → accepted (0022): the tags shut every manager down anyway.
- [Tags are not immediately visible] → 0002 already treats the tag as a hint; not measured here.
- [The machine image is per region] → `ami.id` must belong to the region of `aws.region`; a mismatch fails at the first launch, which the client reports as a failed launch (0003).
- [A failed log upload] → the instance shuts down anyway, and that log is lost (0024).
- [The size limits are not measured on the instance type] → a limitation, recorded in 0013 and in the README.
