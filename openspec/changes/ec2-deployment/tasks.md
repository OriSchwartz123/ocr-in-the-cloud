# Tasks

Every task is first verified locally, with `mvnw.cmd clean verify`, which needs no AWS account, no credentials and no internet (assignment p. 5). Before running one module with `-pl`, run `mvnw.cmd install` first. A task marked **[AWS]** runs only afterwards, with `mvnw.cmd -Paws-tests verify`, with the student's approval, using the credentials of the standard credentials file and the region from `config/app.properties`. Apply stops before the first **[AWS]** task and waits for that approval. A task marked **[AWS] [EC2]** launches an instance: apply stops before **every one** of them and waits for the student's approval (rule 5 of proposal.md). If an AWS test fails, stop and show the error; do not fix it alone. Never write a key in a command, a file or a log.

Safety rules, in every task that launches an instance (proposal.md, rules 1–4): never more than 19 instances, and at most 2 instances of a test at any moment; every instance carries the run's tag from its launch request, and its workers are found by the manager ID (P1); it is terminated (never stopped) in a `finally`, also when the test fails; the run ends with the leftovers check in `us-east-1` and `us-west-2`; shutdown from inside is set to terminate.

Tasks whose content depends on an open question say **(after Q20)** or **(after Q21)**.

## 0. The answers (blocks apply)

- [x] 0.1 Record the student's answers to Q1–Q19: 0002 (Q2, a change for the client; Q5), 0003 (Q3, Q4, Q18), 0009 (Q1's `imds`, Q8, Q18), 0014 (Q11), 0020 (Q15, Q18), 0021 (pointers to 0024), 0022 (Q1, Q19), the new 0024 (Q9, Q10, Q12, Q13's log line, Q14, Q18), and P1–P5 in proposal.md (Q6, Q7, Q13, Q16, Q17); update `docs/decisions/README.md`, `docs/open-questions.md` and `docs/roadmap.md`. Verify: no artifact of this change refers to Q1–Q19 as open. Done before apply, at the student's request.
- [ ] 0.2 Record the student's answers to Q20 and Q21 in the decisions they belong to (0002, 0003, 0009, 0014, 0022, 0024) or as P items, and remove them from proposal.md. Verify: `docs/decisions/README.md` matches.
- [ ] 0.3 Bring design.md (every **pending Q20/Q21**), the delta specs and this file into line with those answers; add the requirements they create (the manager's local argument in `system-settings`, the key of a log in `storage-layout`, the folder of `eng.traineddata`, a manager with no heartbeat yet). Verify: `openspec validate ec2-deployment --strict` passes, and design.md has no "pending".

## 1. Dependencies

- [ ] 1.1 Add the SDK artifacts `ec2` (to `common`) and `imds` (to `common` or `manager`, where the metadata code lives), their version from the SDK BOM (2.57.0) (0009). Verify: `mvnw.cmd clean verify` passes; `mvnw.cmd dependency:tree` shows both at 2.57.0 and no SDK v1 artifact.

## 2. The EC2 code in `common` (design D1, D2, D3)

- [ ] 2.1 `AwsClients.ec2` (0009, "The EC2 client"). Verify with `AwsClientsTest`: the same checks as for the SQS and S3 clients (region, provider class, retry strategy, three attempts against a local server that closes every connection).
- [ ] 2.2 `FakeEc2` in the test code of `common`, and `FakeEc2Test`: instances with a state, tags and a launch time; describe by tag and state; launch with the request recorded; create tags; terminate; and `failNext`. Verify: `FakeEc2Test` passes.
- [ ] 2.3 The class that wraps the EC2 calls (design D1): describe the system's instances in every state but `terminated` (which tag marks them, after Q20), launch one instance, write tags, read the `LaunchTime` of one instance. Verify with its test on `FakeEc2`: the filters sent, the states counted (`stopped` counted, `terminated` not), the tags read back.
- [ ] 2.4 `UnauthorizedOperation` in `AwsErrors.isPermanentAccessFailure` (0020), test first. Verify with `AwsErrorsTest`: the new test fails before the change and passes after it; no EC2 code is recognized as a missing queue or as a receipt handle error.
- [ ] 2.5 The user-data builder (design D3; after Q20 for the folder of `eng.traineddata`, the key of the log and a failed upload). Verify with its test: the decoded text starts with `#!/bin/bash\n`; it has no `credentials=`, no manager's local argument, and nothing that matches an access key, a secret key or a session token; it downloads with `aws s3 cp` from `jars/<role>.jar` to `/opt/dsp-ocr/`; the output goes to `/var/log/dsp-ocr/<role>.log`; after the process, the log upload and then `shutdown -h now`; the manager's line has the six settings, `manager.clients.n` and `worker.files.n`; the worker's line has the six settings, `ocr.tessdata` with no `\`, `queue.worker` and `queue.results`; the base64 decodes back to the same text; the scenarios of "The user-data script", "After the process exits, the log is kept and the instance ends" (the script part), "The user-data carries no secret", "The worker's command line", "The manager's command line" (`instance-management`), and of the `system-settings` delta.
- [ ] 2.6 The launcher (design D2): count, refuse at the cap, refuse at 19 whatever the cap, one `RunInstances` per instance with `LabInstanceProfile`, `instanceInitiatedShutdownBehavior=terminate`, no key pair, the image and type of the settings, the tags in `TagSpecifications`, standard credit mode for a t3 type only, the user-data, and a parameter for extra tags. Verify with its test on `FakeEc2`: the scenarios of "Every instance is launched with the instance profile", "Shutdown from inside terminates the instance", "A t3 instance is launched in standard credit mode", "One instance per launch request", "The tags are in the launch request" and "The system's instances are counted before every launch"; a cap of 19 with 19 instances launches nothing; a failed launch throws.
- [ ] 2.7 The EC2 part of the tests' safety (design D8; the key of the run's tag after Q20): the run's tag, the pre-launch checks (P2, and the count of every instance in the region that is not `terminated`: refuse above 2 for the test or 19 in total), termination by the run's tag and the manager ID in a `finally`, with a wait until `terminated`, and an EC2 part of `AwsLeftoversCheck` for both regions. Verify locally with `AwsLeftoversCheckTest` and a new test on `FakeEc2`: an instance with the run's tag, or with the run's manager ID, in any state but `terminated` fails the check; a `stopped` one fails it too; termination never calls stop; a fourth instance in the region makes the pre-launch check refuse.

## 3. The client (design D4, D5)

- [ ] 3.1 The check for an available manager, by one read (0002; after Q20 for a heartbeat ahead of the clock, after Q21 for a manager with no heartbeat yet). Verify with `TaskRunTest` on `FakeEc2`: the scenarios of "An available manager" and "The client judges the heartbeat by one read" (`instance-management`), and "An available manager exists" (`local-application`); the tags are read in one call.
- [ ] 3.2 The upload of the JARs (design D5; after Q20 for where the JARs are and how "differs" is checked). Verify with `TaskRunTest` on `FakeS3`: the scenarios of "The client uploads the JARs before it launches a manager"; a missing local JAR is a failed step and no manager is launched.
- [ ] 3.3 Launching a manager, a full system and a failed launch (0003, 0020). Verify with `TaskRunTest` on `FakeEc2`: the scenarios of "The client launches a manager only when none is available", "A full system is reported" and "A failed manager launch is reported"; `terminate` is still sent when given; `UnauthorizedOperation` stops the client as in "A permanent access failure stops the client"; expired credentials in an EC2 call behave as in SQS and S3.
- [ ] 3.4 Update `docs/architecture.md` (the client's steps 6–8 are no longer "Not built yet"; the check by one read, 0002; the JARs, 0009; "full" and a failed launch, 0020). Verify: the text matches the specs of this change, with the decisions named.

## 4. The manager (design D6, D7)

- [ ] 4.1 The manager's local argument (0022; its name, values and default after Q20), in `ManagerArguments`. Verify with `ManagerArgumentsTest`: the scenarios that 0.3 adds to `system-settings`; and with `ManagerTest`, "The manager on a local computer": with the argument no call to EC2 or to the metadata service.
- [ ] 4.2 The instance ID from the metadata service and the `LaunchTime` source on EC2 (0022). Verify with `ManagerTest`, with fakes of the metadata service and of EC2: "The manager's instance ID and launch time on EC2"; the rule of the `manager` delta with the new source; every existing test of the rule passes unchanged; a failure in these steps exits with status 1 before any thread starts.
- [ ] 4.3 The manager's tags at startup and the number of clients (0002). Verify with `ManagerLoopTest` on `FakeEc2`: the scenarios of "The manager tags its own instance"; the manager never writes the "marked for shutdown" key.
- [ ] 4.4 The heartbeat thread (0002). Verify with a test with an interval of milliseconds and a test clock: the value is the manager's clock time and changes between rounds; a round that throws is logged and the next round runs; `UnauthorizedOperation` stops the manager with status 1 ("A failure that will not change stops the manager").
- [ ] 4.5 The scaling thread (0003, design D7). Verify with `ManagerLoopTest` on `FakeSqs` and `FakeEc2`: the three scenarios of "The manager's target number of workers"; "When the target is computed", both scenarios; "A failed worker launch does not stop the manager"; k counts a `stopped` worker of this manager and not a worker of another manager; two requests to run at once give one computation after the other, never two launches for one free slot.
- [ ] 4.6 Update `docs/architecture.md` (the manager's startup steps 5–6 and main loop steps 5–7, the local argument). Verify: the text matches the specs of this change.

## 5. The worker

- [ ] 5.1 One info line per image (0024; its fields after Q20), test first. Verify with `WorkerLoopTest`: the scenarios of "One log line per image"; one line per image for a success, a permanent error and a transient error; every other test of `worker` passes unchanged.

## 6. The machine image and the JARs (design D9)

- [ ] 6.1 **[AWS] [EC2]** Build `ocr-base-v2` (0024; after Q20 for how, the folder of `eng.traineddata` and the package `time`), from one instance with the run's tag, terminated at the end. Verify: the checks of design D9 on the instance; the image is `available` in the region of the settings; the steps recorded in `docs/experiments/ocr-base-v2.md`; the student updates `ami.id` in `config/app.properties`; the leftovers check of both regions passes.

## 7. On EC2 (design D8, D11)

- [ ] 7.1 **[AWS] [EC2]** One manager launched by the client's code, with the run's tag, the cap of 4, and no task, then a `terminate` from the test. Verify: before it, the checks of P2; the instance has the tags of "The manager tags its own instance" and the standard credit mode; its heartbeat changes between two reads 30 seconds apart; after `terminate` its log in S3 names the instance profile as its source, its instance ID and its `LaunchTime`, and its instance becomes `terminated` (0024); the leftovers check of both regions and the checks of P2 pass.
- [ ] 7.2 **[AWS] [EC2]** A `terminate` sent while the instance boots (0008, the `manager` delta): the test launches a manager and sends `terminate` right after the launch request returns. Verify: the manager shuts down (its worker queue and results queue are deleted, its log in S3 has the shutdown, its instance becomes `terminated`); the leftovers check of both regions passes.
- [ ] 7.3 **[AWS] [EC2]** A full run on EC2, at most 2 instances: one local client on `samples/input-example.txt`, one manager, and the one worker it launches; with it, a second task whose input file key does not exist (P4, design D11). Verify: the output matches the local run of `local-integration` line by line, except lines whose links behave differently from EC2; the second task's client gets `input file not found` — if the manager exits on `AccessDenied` instead, stop and ask the student (P4); the worker carries the manager ID (P1) and its log has one line per image; everything ends `terminated`; the leftovers check of both regions and the checks of P2 pass; the run recorded in `docs/experiments/`, and the result of P4 in `docs/experiments/aws-environment-test.md`.

## 8. The measurement (design D10, P3)

- [ ] 8.1 **[AWS] [EC2]** The measurement on `micro`, one worker launched by the test with queues of the test's prefix (after Q20 for the peak memory and the images at the limits). Verify: the record in `docs/experiments/ec2-measurement.md`; the instance terminated; the leftovers check of both regions passes.
- [ ] 8.2 **[AWS] [EC2]** The same on `small`, only after 8.1 has ended (one instance at a time). Verify: as 8.1.
- [ ] 8.3 The student decides from the measurement the worker's instance type (0024), the visibility timeout of the worker queue and the extension interval (0007), the number of processing threads (0021), and the size limits (0013). Record each in its decision, and remove the closed items from `docs/open-questions.md`; if a value changes, add its delta to the `worker` or `message-protocol` spec, write the test first, then change the code. Verify: `mvnw.cmd clean verify` passes, and the changed constants have tests.

## 9. `barcodesoft.com` (P5)

- [ ] 9.1 `curl` from the student's computer against the two links of `barcodesoft.com`, over HTTP/2 and over HTTP/1.1, recorded in `docs/experiments/`. Verify: the record has the commands, the status codes and the errors; the student decides between the options of the open question, and the decision is recorded; a change to the worker, if any, is a new task with its test written first.

## 10. Documents

- [ ] 10.1 Update `docs/roadmap.md` (item 9: what was done, what moved), `docs/open-questions.md`, and `docs/glossary.md` if a new term was used. Verify: every closed item is gone from `docs/open-questions.md`, and no document refers to a Q of this change as open.

## Workflow follow-up

- Archive the change only when the student asks for it.
