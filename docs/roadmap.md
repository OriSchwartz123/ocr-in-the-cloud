# Suggested order of OpenSpec changes

Based on the assignment's recommended order (p. 5): each component locally, then together locally, then on AWS. A suggestion, not a decision – may be changed.

Terms follow `docs/glossary.md`. "Close first" items are quoted from `docs/open-questions.md`, with their section in parentheses.

## Planned capabilities

Every change writes its requirements into these specs (`openspec/specs/<capability>/`), adding to a capability that already exists instead of creating a new spec for the same subject. A new capability is added only when a requirement fits none of them, and the reason is stated in that change's proposal.

- `message-protocol`: the queues, the message types and their fields, the JSON encoding, and how every consumer handles a message that fails to decode.
- `system-settings`: the non-secret settings, where each component reads them from, and their validation.
- `build-and-packaging`: the Maven build, the modules, their dependencies, and the runnable JARs.
- `local-application`: the client — its command-line arguments, submitting a task, waiting for the done message, and building the HTML.
- `manager`: receiving tasks, splitting them into image tasks, collecting OCR results, the summary file, and the done message.
- `worker`: processing an image task — OCR, error classification, uploading the text, the OCR result.
- `instance-management`: launching instances, tags, the global instance cap and the per-manager worker cap, scaling workers up and down, and the heartbeat.
- `storage-layout`: the structure in S3 — the bucket, the `jars` folder, the task folders, and the format of the summary file.
- `lifecycle-and-cleanup`: manager shutdown, `terminate`, recovery from a crash, the client's safety net, a worker that terminates itself, and the cleanup script.

## 1. project-skeleton

- Includes: the multi-module Maven project (`common`, `local-app`, `manager`, `worker`); the message classes and JSON serialization in `common`; configuration loading; the Maven Wrapper, so that the project can be built without installing Maven.
- Depends on decisions: 0005, 0009, 0011, 0012.
- Adds to capabilities: `message-protocol`, `system-settings`, `build-and-packaging`, `local-application`.
- Close first: none.

## 2. worker-ocr-local

- Includes: OCR of a single image from a link; error classification; no AWS.
- Depends on decisions: 0005, 0007, 0010, 0013, 0014.
- Adds to capabilities: `worker`, `build-and-packaging` (the OCR dependencies, only in `worker`), `system-settings` (the worker's `ocr.tessdata` argument, 0014).
- Closed by 0013:
  - "Error classification — the exact list of permanent errors and transient errors, to be set according to the OCR experiment (the handling of each type, and the default for an exception on neither list, are decided in 0007)." (Worker)

## 3. local-app-local

- Includes: reading the summary file, and the texts from a local folder in place of S3; generating the HTML with escaping, matching `samples/output-example.html`; writing the output file; the checks of the output file argument. Creating the new task message moved to item 5 (`client-aws-wiring`; it was first moved to item 4, which was later split), and parsing the input file was removed: the manager does it (`local-app-local` proposal, P2).
- Depends on decisions: 0005, 0006, 0013, 0017–0019.
- Adds to capabilities: `local-application`, `storage-layout` (the format of the summary file).
- Close first: none.

## 4. sqs-s3-plumbing

- Includes: the SQS and S3 code that every component shares, in `common`, and its tests against AWS. No call to EC2, and no change to the client's run; connecting the client is item 5 (`sqs-s3-plumbing` proposal, P1).
  - Creating the AWS clients: the region from the settings, one source of credentials per component (0009), and the retry strategy `RetryMode.STANDARD` set explicitly for every component (0020).
  - The queue names, with the fixed prefix `dsp-ocr` (0001).
  - Creating and deleting a queue, with the visibility timeout of the shared input queue (0007); sending a message; deleting a message; extending the visibility timeout and releasing a message.
  - The shared receive method: long polling, one message, the receive count, and logging and deleting a message that fails to decode, used by every consumer (0007, 0012).
  - S3: creating the bucket if it does not exist, uploading a file, reading an object, and deleting every object of a task folder (0006).
  - Recognizing expired credentials and a queue that does not exist (0020).
  - Tests against AWS that run only on request, with a name prefix unique to each run, and a check that nothing with the prefix is left (`sqs-s3-plumbing` proposal, P3, P4).
  - Checks in the first run, against SDK 2.57.0: the retry policy that each client actually uses (that it is `standard`, with three attempts in total; the documentation was read for the latest version); the error code that SQS and S3 return for expired credentials; the exception for a queue that does not exist; and a delete with a receipt handle after the visibility timeout has passed.
- Depends on decisions: 0001, 0006, 0007, 0009, 0012, 0020.
- Adds to capabilities: `message-protocol` (the queue names, the receive method, extending and releasing a message), `storage-layout` (the bucket, deleting a task folder), `system-settings` (the region and the source of the credentials of every AWS client), `build-and-packaging` (the SQS and S3 artifacts in `common`, the AWS tests).
- Close first: none.
- Closed by 0020 (the client's failure policy):
  - "Retries on network failures." (Infrastructure): the SDK's `RetryMode.STANDARD`, three attempts in total, set explicitly.
- Closed by 0006:
  - "Global namespace versus Account Regional namespace for the S3 bucket." (Infrastructure): Global.
- Closes when its check is done: "The error code that SQS and S3 return for expired credentials" (Verify in the lab or in the documentation).
- Implements the answers recorded in the `sqs-s3-plumbing` proposal: 0001 ("The names of the queues", Q2), 0009 ("The source of the credentials in the code", Q3), 0020 ("The retry strategy of every component", Q4).

## 5. client-aws-wiring

- Includes: the client's run against SQS and S3, without EC2: generating the task ID; creating the bucket and the shared input queue if they do not exist; uploading the input file; creating the response queue; creating and sending the new task message (`local-app-local` proposal, P2); waiting for the done message; building the HTML from S3; deleting the done message, the response queue and the task folder; and sending the `terminate` message. Only the message: tagging the managers as "marked for shutdown" is EC2, and is listed in item 10 (0008). Moved out of item 4 by the `sqs-s3-plumbing` proposal, P1.
- Carried over from `local-app-local` (archived; its design.md has the section "Errors leaving `HtmlOutput.build`"):
  - An S3 implementation of `TextReader` that maps "no such key" to an empty `Optional`, decodes with a reporting UTF-8 decoder and not `new String(bytes, UTF_8)`, and has its own test with invalid bytes (0018).
  - Calling `HtmlOutput.build` from `LocalApplication.run` after the done message and before it is deleted (0007); printing `SummaryException` and other errors and returning a non-zero status.
  - Creating and sending the new task message (P2).
  - Opening the summary file, and handling a summary file that does not exist as 0018 requires (the error and no output), because `HtmlOutput.build` receives an already open reader.
  - The S3 `TextReader` wraps every failure, including SDK exceptions, in an `IOException`, so that it becomes `text unreadable` and does not stop the whole build; `HtmlReport` catches only `IOException`. With a test that proves it: a fake S3 client that throws an SDK exception (not an `IOException`) gives `text unreadable` for that line, and the other lines are written. Expired credentials are the one exception (0020).
  - The client's failure policy of 0020: the exit status and the message when the HTML cannot be built, `terminate` sent at the end whatever failed except after expired credentials, the loop that waits 20 seconds and goes on to the next round, a response queue that was deleted, and the message and exit status for expired credentials.
  - Moved from `sqs-s3-plumbing`, task 8.3: verifying the error code of expired credentials, by the procedure of its design D11. The test `ExpiredCredentialsAwsTest` is already in `common`; run it with `AWS_PROFILE=expired-check` after the credentials of that profile have expired (the profile stays in the credentials file until then). Then record the codes in `docs/experiments/aws-environment-test.md`, update `AwsErrors.EXPIRED_CREDENTIALS_CODES` and its test if the code is not `ExpiredToken`, remove the item from `docs/open-questions.md`, update 0020's Consequences, and delete the profile.
- Depends on decisions: 0001, 0005, 0006, 0007, 0008, 0012, 0018, 0019, 0020.
- Adds to capabilities: `local-application` (the client's run and its failure policy), `storage-layout` (the key of the input file).
- Close first: none.
- Closed by 0020 (the client's failure policy):
  - "What does the client do when building the HTML fails?" (sqs-s3-plumbing)
  - "What happens when the local application's credentials expire in the middle of a run." (Infrastructure)
  - "A client that crashed midway — can it resume?" (Local application): no; added to `docs/improvements.md`.
- Implements the answers recorded in the `sqs-s3-plumbing` proposal: 0006 ("The key of the input file", Q9), 0012 ("A done message of another task", Q8), 0020 ("Expired credentials while the texts are read", Q5; "`terminate` after any failure", Q6; "A response queue that no longer exists", Q7; "A summary file that does not exist", Q10).
- Implements the answers recorded in the `client-aws-wiring` proposal: 0005 ("The client ID", Q1), 0009 ("No credentials at the client's startup", Q2), 0020 ("A summary file that is not valid UTF-8", Q3; "`terminate` when the URL of the shared input queue is not known", Q6).

## 6. worker-loop

- Includes: the full worker loop against real SQS and S3, run locally: the arguments `credentials`, `queue.worker` and `queue.results`; the check of the credentials at startup; 2 processing threads with an OCR engine each; the scheduler that extends the visibility timeouts; the limit of 5 minutes per message; the worker's handling of failed calls to SQS and S3; uploading a text to `tasks/<task ID>/texts/<line number>.txt`; creating a worker queue in `common`; the tests left from `worker-ocr-local`. No call to EC2, and no measurement (moved to item 9, `worker-loop` proposal, P1).
- Depends on decisions: 0001, 0005, 0006, 0007, 0009, 0011, 0012, 0013, 0020, 0021.
- Adds to capabilities: `worker`, `system-settings` (the worker's arguments and its check of the credentials), `storage-layout` (the key of a text object), `message-protocol` (creating the worker queue), `build-and-packaging` (the worker's tests use the test JAR of `common`).
- Close first: none.
- Implements the answers recorded in the `worker-loop` proposal: 0011 ("The worker's queue URL arguments", Q1), 0001 ("Creating the worker queue before the manager exists", Q2), 0009 ("No credentials at the worker's startup", Q3), 0021 (Q4–Q9), 0006 ("The key of a text object", Q10). Q11 and Q12 are P1 and P2 of the proposal.
- Closed by 0021: "Is one bytedeco `TessBaseAPI` instance safe to use from several threads?", "How many images in parallel?" (the instance type stays with item 9) and "A worker that is stuck and not dead." (Worker).
- Closed by P2: "Add tests for conditions the worker code classifies but no test covers?" (worker-loop).
- Changed during apply: the real SQS gave `InvalidParameterValue` for an extension with the handle of a deleted message, and succeeded for one with the handle of an earlier receive; recorded in 0021 ("The code of an invalid receipt handle on AWS") and in `docs/experiments/aws-environment-test.md`; the question about the code of an expired receipt handle is closed. Unknown exceptions of an image are logged with a stack trace (P3 of the proposal). `Worker` takes an `Environment` (credentials check, clients, engines, pause, log, times) so that the loop is tested on the fakes.

## 7. manager-core

- Includes: receiving tasks only when the manager has free capacity; splitting a task into image tasks; collecting results by line number; building the summary file; sending the done message. Run locally.
- Depends on decisions: 0001, 0003, 0004, 0005, 0006, 0007, 0008, 0009, 0012, 0017, 0020, 0022, 0023.
- Adds to capabilities: `manager`, `storage-layout` (writing the summary file).
- Close first:
  - "Which threads, and what is the role of each one?" (Manager)
  - "Blank lines and a final line break in the input file" (manager-core), together with an input file with no links (0019).
- Closed by 0022: "Which threads, and what is the role of each one?" (Manager): the input thread and the results thread only receive, and a pool keyed by the task ID does the work.
- Closed by 0023: "Blank lines and a final line break in the input file", the question on summary lines that cannot be written as UTF-8 (manager-core), and 0019's input file with no links.
- Implements the answers recorded in the `manager-core` proposal: 0022 (Q1, Q1.1, Q6, Q8, Q9, Q9.4, Q10, Q11, Q13, Q14.2), 0023 (Q2, Q3), 0001 ("The names of the worker queue and the results queue", Q4), 0004 ("How the manager gets the two values", Q5.1), 0009 ("No credentials at the manager's startup", Q5.2), 0006 ("The key of the summary file", Q12), 0005 ("A task that could not be processed", Q14.1), 0020 ("A done message with an error", Q14.3). Q7 is P1 of the proposal.
- The launch time of the manager comes from one interface; in this change its source is the start of the process, by the computer's clock. Item 9 replaces the source (0022, "The launch time").
- Adds to capabilities, in addition: `message-protocol` (the names of the manager's queues, the send time in the receive, the done message with an error), `system-settings` (the manager's arguments), `local-application` (an input file with no links, a done message with an error), `build-and-packaging` (the manager's tests use the test JAR of `common`).

## 8. local-integration

- Includes: all three components together on one machine, from their JARs, against the real SQS and S3, with no call to EC2: one manager, two workers, and two clients started together, client A on `samples/input-example.txt` and client B on its first 5 lines, all with `manager-clients-n` = 2 and `worker-files-n` = 12; client B sends `terminate`. The output is compared by the student in a browser with `samples/output-example.html`, and the run is recorded in `docs/experiments/local-integration.md`.
- Depends on decisions: 0001, 0004, 0007, 0008, 0009, 0011, 0014, 0018, 0021, 0022.
- Adds to capabilities: none; it verifies the existing ones together (`skip_specs`). A gap that it finds is added to the capability it belongs to.
- Close first: none.
- Implements the answers recorded in the `local-integration` proposal, all process decisions: P1 (a worker gets its manager's queue URLs from the manager's startup log line, copied by hand), P2 (the system's names, checks in the AWS console, and at the end the student is asked whether to delete `dsp-ocr-input` and the bucket), P3 (two workers, `worker-files-n` = 12), P4 (two clients, `manager-clients-n` = 2), P5 (`terminate` from one client, the clients started together, and the manager's log checked that both tasks were received before it), P6 (the output in `out/`, the record in `docs/experiments/`).
- Closes the local half of "Testing two clients in parallel, and 2 and 3 managers in parallel (0015)" (Testing and submission); two clients on EC2 and the managers stay for item 12.

## 9. ec2-deployment

- Includes: tags and heartbeat; launching managers and workers; the global instance cap and the per-manager worker cap; user-data; JARs in S3; our own machine image (AMI) with Java 17; shutdown from inside set to terminate.
- Includes replacing the source of the manager's launch time (0022, "The launch time"): `manager-core` takes the start of the process, by the computer's clock; on EC2 the source becomes the launch time of the manager's instance, by the AWS clock, as 0008 names it, behind the same interface. Which call gives it (`LaunchTime` of `DescribeInstances`, or `pendingTime` of the instance identity document in the metadata service, without a call to EC2) is checked in this change. With the source, a test against AWS that a `terminate` sent while the instance boots shuts the manager down (0008).
- Includes the measurement moved from `worker-loop` (its proposal, P1), as a task of its own, on the chosen worker instance type:
  - The time per image (download and OCR), and from it the final visibility timeout of the worker queue and its extension interval (0007).
  - The memory of the worker process with its 2 OCR engines, against the memory of `nano` (0.5 GB) and `micro` (1 GB), and from it the number of processing threads (0021).
  - The image size limits, 10 MB and 25 million pixels (0013).
  - Each value that changes is recorded in its decision, with the measurement in `docs/experiments/`.
- Depends on decisions: 0002, 0003, 0007, 0008, 0009, 0010, 0013, 0014, 0020, 0021, 0022, 0024.
- Adds to capabilities: `instance-management`, `storage-layout` (the `jars` folder), `system-settings` (the launch arguments in user-data), `manager`, `local-application`, `worker` (one log line per image).
- Close first:
  - "The source of `eng.traineddata` for the worker: in the machine image, or downloaded from S3 on every startup. And which version: `tessdata`, `tessdata_fast` or `tessdata_best` (on Windows `tessdata` was tested, on Linux the file from the Ubuntu package; the two gave different texts, `docs/experiments/ocr-comparison.md`)." (Worker)
  - The CPU credit mode of t3 instances, together with choosing the worker's instance type (Worker).
  - What user-data does after the worker process exits (0021).
- Closed by its measurement (task 8.4): "The final visibility timeout value for the worker queue" (Parameters), and "The worker's instance type" (Worker).
- Closed by the answers to Q1–Q19 of the `ec2-deployment` proposal: the source of `eng.traineddata` and its version (0014: in the machine image, `tessdata`); the CPU credit mode (0024: standard for every t3 instance; the worker's instance type after the measurement, on `micro` and `small`); what user-data does after the process exits (0024: the log to S3, then shutdown). The source of the launch time: `LaunchTime` of `DescribeInstances`, with the instance ID from the metadata service (0022). The question on `barcodesoft.com` was checked (P5), found to be the downloader's own cancel on an HTTP/2 stream, and fixed (0013, task 9.2).
- Status on 2026-11-15 (done and archived as `2026-11-15-ec2-deployment`; the delta specs were synced to `openspec/specs`):
  - Done and tested on the fakes and on AWS: the EC2 code in `common` (the wrapper, the launcher with the cap and the hard limit of 19, user-data, `FakeEc2`); the client's check of the managers by one read, the upload of the JARs, and the launch of a manager; in the manager, the instance ID and the `LaunchTime` on EC2, its tags and the number of clients, the heartbeat thread and the scaling thread (scale-up only); the worker's line per image; the machine image `ocr-base-v2` (`docs/experiments/ocr-base-v2.md`).
  - On AWS (`docs/experiments/ec2-manager-start.md`, `docs/experiments/ec2-full-run.md`): one manager with no task; a `terminate` sent while the instance boots; a full run with one client, one manager and one worker (at most 2 instances), whose output equals the local one and which ends with every instance `terminated` by itself, through user-data; and P4 (a missing input file ends as `input file not found` under `LabInstanceProfile`).
  - The size limits on the computer (8.1, `docs/experiments/ec2-measurement.md`, part 1).
  - The measurement on EC2 (8.2, 8.3: `t3.micro` twice; `t3.small` once without the 10 MB image, and once with it, which gave no result in 12 minutes and was not repeated) and the decisions from it (8.4, 0024, 0007, 0021, 0013): the worker on `t3.small`, the manager on `t3.small`, a t3 manager in standard and a t3 worker in unlimited credit mode, the visibility timeout of 60 seconds and the extension every 20 seconds, the 2 threads and the size limits all unchanged, and the worst case of 0013 recorded as a known limitation. The hypothesis that the 10 times between two `micro` runs was credits was not verified; the decision does not depend on it.
  - Closed from the open questions: the worker's instance type, the CPU credit mode, the final visibility timeout of the worker queue, and `barcodesoft.com` (fixed in the downloader, task 9.2). Left open, for item 10: the log of a worker that is terminated from outside.
  - Moved to item 10 (`scaling-and-lifecycle`), as the specs of this change say: scale-down, the manager's check of the "marked for shutdown" tag, terminating the manager's workers at its shutdown, and the client's tagging of the managers. In the full run the worker ended by itself because the manager's queues were deleted (0021), not because the manager terminated it.
- Implements the answers recorded in the `ec2-deployment` proposal: 0002 (Q2, a change for the client; Q5), 0003 (Q3, Q4, Q18), 0009 (Q1's `imds`, Q8, Q18), 0014 (Q11), 0020 (Q15, Q18), 0022 (Q1, Q19), the new 0024 (Q9, Q10, Q12, Q13's log line, Q14, Q18). Q6, Q7, Q13, Q16 and Q17 are P1–P5 of the proposal. Then Q21 (a manager that is starting) in 0002 and 0008, and Q20 (the details) in 0002, 0003, 0009 (`dist/`), 0013 (the size limits measured on the computer), 0014 (`/opt/tessdata`), 0022 (`environment`), 0024, and P1 (the key `dsp-ocr:test-run`).

## 10. scaling-and-lifecycle

- Includes: scale-down with hysteresis; manager shutdown with no clients; `terminate` via tags: the client tags every manager instance as "marked for shutdown", and the manager reacts to the tag and to the `terminate` message (0008); the client already sends the message from item 5 (`client-aws-wiring`); recovery from a manager crash; the worker's watch on its manager's heartbeat: if the heartbeat is dead, the worker deletes its manager's worker queue and results queue and terminates itself at once, without finishing its work (0008; not built in `worker-loop`, which only stops the worker when its queues disappear); the client's safety net.
- Depends on decisions: 0003, 0008.
- Adds to capabilities: `instance-management` (scale-down), `lifecycle-and-cleanup`.
- Close first:
  - "The hysteresis values — threshold, time and margin." (Parameters)
  - "How often the client's safety net checks." (Parameters)
- Closed by the answers to Q1–Q15 of the `scaling-and-lifecycle` proposal: the hysteresis values, scale-down by `TerminateInstances`, and the k of the scale-down (0003, "Scale-down"); the log uploaded while the process runs (0024); the key `dsp-ocr:marked-for-shutdown` read by `DescribeInstances`, the order of the shutdown, a task received during it, 5 minutes with no clients, the worker's `manager.instance` and `environment`, the details of its watch, the safety net once a minute, and the client's marking (0008); a live manager, and a marked manager not available (0002). From `docs/open-questions.md`: the three items of Parameters, "Allow tags in instance metadata" and the log of an instance terminated from outside (Manager). The tests on EC2 (Q14) are P1 of the proposal.

- Status on 2026-11-15 (done; archived as `2026-11-15-scaling-and-lifecycle` when the student asks):
  - Done and tested on the fakes: scale-down with hysteresis (margin 1, 3 rounds, `TerminateInstances`, a `shutting-down` worker left out of the scale-down's k only); one shutdown procedure for the three triggers (the tag `dsp-ocr:marked-for-shutdown`, a `terminate` message sent after the launch, no clients for 5 minutes), in the order of the assignment; a task received after the shutdown started is released; the worker's watch on its manager (`manager.instance`, `environment`) and its end with the manager's queues deleted; the client's marking at `terminate` and its safety net once a minute; a live manager and an available manager told apart (a marked manager is neither); user-data uploads the log every 30 seconds; `PeriodicTask` moved to `common`; a round that the shutdown cuts short is logged as information.
  - On AWS (`docs/experiments/ec2-lifecycle.md`): E1 (a mark alone shuts a manager down), E2 (a full run: the manager terminates its worker, the worker's log kept), E3 (a manager terminated from outside in the middle of a task: the worker ends, the safety net launches manager 2, which finishes the task), E4 (scale-down after 86 seconds, the manager shuts down after 329 seconds with no clients, the periodic upload seen). At most 4 instances at any moment, and no leftovers in either region after any run.
  - Not shown on AWS: the worker's three reads with no change of the heartbeat (the instance had ended), and a crash before the task is received. Both are in `docs/open-questions.md`, and the hypothesis (not verified) that in E3 the task returned when its visibility timeout ended.
  - A known limitation, accepted: a client whose task runs at a manager that another client marked may launch an unnecessary manager (0002, README, `docs/improvements.md`).

## 11. cleanup-script

- Includes: cleanup at the end of a session — instances, queues and S3. Also run between versions, before uploading new JARs, so that components of different versions never run together (0012).
- Depends on decisions: 0008, 0012.
- Adds to capabilities: `lifecycle-and-cleanup`.
- Close first:
  - "What exactly the cleanup script does." (Infrastructure)
- Closed by the answers to Q1–Q9 of the `cleanup-script` proposal, recorded in 0008 ("The cleanup script"), together with D3 (the order: instances, queues, files) and D5 (each check reads the instances again) of its design: a second main class in `local-app.jar`; a preview, deleted only after `yes` or `--yes`, and status 1 after a refusal; `jars/` and `logs/` deleted, the bucket kept empty; test buckets deleted and reported; both regions cleaned; up to 5 minutes for `terminated`; the other steps go on after a failed one, and status 1 at the end. The 60 seconds before `dsp-ocr-input` can be created again go into the README.
- Closes "Verifying that no instance or file is left." (Testing and submission), at the student's request: the cleanup script's final report is the answer (status 0 only if nothing of the system is left, in both regions), together with the check of every instance after a run.
- Status on 2026-11-15 (done): `Cleanup` and `CleanupRun` in `local-app` (a second main class of `local-app.jar`), with the shared code in `common` (`Queues.urlsWithPrefix`, `Queues.deleteQueueIfExists`, `Storage.keys`, `bucketExists`, `bucketsWithPrefix`, `deleteBucket`, `deleteAllObjects`); tested on the fakes and on AWS with the scope of a test run (4.1, 4.2), and once on the real system after a real run on the sample file (`docs/experiments/cleanup.md`, `docs/experiments/final-run.md`); the README and `docs/architecture.md` describe it.

## 12. readme-and-measurement

- Includes: the README with all mandatory sections; a run on the sample input file with timing; the improvements from `docs/improvements.md`. In the "How to run" section: S3 bucket names are global, shared by every AWS account, so whoever runs the system, the examiner included, must choose a unique `s3.bucket` in `config/app.properties`; a name that another account owns gives `AccessDenied` (found in `local-integration`). In addition, two README sections:
  - "OCR library choice": what was tested, how, the results from Windows and from Linux, and why bytedeco was chosen (`docs/experiments/ocr-comparison.md`, 0010).
  - "AWS Academy environment check" (`docs/experiments/aws-environment-test.md`).
- Demonstration of three managers in parallel (0015). The recipe:
  - Run three clients at the same time, each with `manager-clients-n` = 1 and `worker-files-n` larger than the number of lines in its input file (for the sample file of 24 lines, for example 25; any n above 24 gives one worker per manager).
  - With `manager-clients-n` = 1, a manager that serves one client is full, so the second and the third client find no available manager and each launches its own (0002, 0004).
  - With n larger than the number of lines, m = ceil(lines / n) = 1, so each manager launches one worker: 3 managers and 3 workers, 6 instances under the global instance cap of 9 (0003).
  - Why a small n can prevent the third manager: the per-manager worker cap is the cap minus 3, 6 with a cap of 9, and it reserves a slot for only one more manager and one worker of its own (0003). With the sample file and n = 1, m = 24, so the first manager launches min(24, 6, free slots) = 6 workers: 7 instances. The second manager is the 8th instance and launches one worker into the last free slot: 9 instances. A third client that counts the running instances after that finds the cap full, reports that the system is full and exits (0003). Whether this happens depends on timing: if all three clients count the instances before the first manager has launched its workers, all three managers are launched (3 instances), and the first manager to compute its target can take all 6 free slots, which leaves the other two managers with no worker until it scales down (0003). With a large n the total stays at 6 whatever the timing, so the demonstration is repeatable.
- Depends on decisions: 0010, 0015.
- Adds to capabilities: none; documentation and measurement only.
- Close first:
  - "Measuring the run time on the sample file." (Testing and submission): closed by the run in `docs/experiments/final-run.md` (1 minute 45.3 seconds, n = 5), which the README's "Run details" reports.
