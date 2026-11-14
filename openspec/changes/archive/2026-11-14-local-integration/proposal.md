# Proposal

## Why

Each component has run against the real SQS and S3 alone, and the others were played by a test: the client against a fake manager (`client-aws-wiring`), the worker against a test that played the manager (`worker-loop`), and the manager against a test that played the worker (`manager-core`). The three have never run together. This is item 8 of `docs/roadmap.md`: the real client, manager and workers, all on the local computer, against the real SQS and S3, on `samples/input-example.txt`, before any of them runs on EC2 (assignment p. 5).

## What Changes

- A run of the whole system on one computer, from the repository root, with the three JARs that `mvnw.cmd clean verify` builds:
  - One manager, `java -jar manager/target/manager.jar`, with the six settings of `config/app.properties` as arguments, `credentials=profile`, `manager.clients.n=2` and `worker.files.n=12` (0004, 0009, 0011; P3, P4).
  - Two workers, `java -jar worker/target/worker.jar`, with the six settings, `credentials=profile`, `ocr.tessdata` set to the `tessdata` folder of the repository, and the URLs of the manager's worker queue and results queue, copied from the manager's startup log line, as `queue.worker` and `queue.results` (0001, 0011, 0014; P1, P3).
  - Two clients started together, `java -jar local-app/target/local-app.jar <input file> <output file> 2 12 [terminate]`: client A on `samples/input-example.txt`, client B on the first 5 lines of the sample with `terminate` (0009; P4, P5).
- A check in the AWS console of what is in AWS before the run and after it (P2).
- The output of the run on the sample file is saved in `out/`, and a record of the run in `docs/experiments/local-integration.md` (P6). The student compares the output in a browser with `samples/output-example.html`.
- At the end, the shared input queue and the bucket, which the run leaves by design, are recorded, and the student is asked whether to delete them (P2).
- No change to the product's behavior. A gap that the run finds is not fixed in this change without the student's approval; it is recorded, and added to the capability it belongs to (`docs/roadmap.md`, item 8).
- No call to EC2, by any component or by any task.

## Decisions and open questions

- Implements no new decision. It runs together what 0001, 0004–0009, 0011–0014 and 0017–0023 already decided.
- Closes in `docs/open-questions.md` the local half of "Testing two clients in parallel, and 2 and 3 managers in parallel (0015)" (Testing and submission): two clients in parallel on one computer (P4). Two clients on EC2, and 2 and 3 managers in parallel, stay open, for item 12.
- Opens nothing in `docs/open-questions.md`.
- The student's answers to Q1–Q6 of this proposal are all process decisions (the way this change is run and tested), and none changes the product, so they are recorded below as P1–P6, and not in `docs/decisions/`.

### P1. A local worker gets its manager's queue URLs from the manager's log (Q1)

- Context: the manager generates its ID, a UUID, at startup, and names its queues by it (0001); the worker needs their URLs as arguments (0011). On EC2 the manager puts them in the worker's user-data; locally no one launches the worker.
- Decision: each component is started by hand in its own terminal. The manager first; then the two URLs are copied from its startup log line, which already has them, into the command line of each worker; then the clients.
- Why: no code; the same command lines that user-data will run in `ec2-deployment`.
- Options considered and rejected:
  - A PowerShell script that starts the manager, takes the two URLs from its startup line, and starts the workers and then the clients: repeatable, but a script to explain in the exam, which breaks when the text of the log changes.
  - The manager writes its two URLs to a local file named by a new argument: an argument and code that exist only for a local run, and a change to the `manager` and `system-settings` specs.
  - A manager argument that fixes the manager ID: contradicts 0001 ("a UUID that the manager generates at startup"), and two managers given the same ID would share their queues.
- Consequences: steps by hand in a forced order. A copying mistake gives a worker that stops at once with a missing queue (0021); it is started again with the right URL, and no message is lost.

### P2. The run uses the system's names, and the checks are made in the AWS console (Q2)

- Context: the rules of this project's design say that a test against AWS uses a name prefix unique to each run, deletes what it created even when it fails, and ends with a check that nothing with the prefix is left. The real JARs use the system's names: the prefix `dsp-ocr` (0001) and the bucket of `config/app.properties`. There is no AWS CLI on this computer.
- Decision: the run is a run of the product, not an automated test, so it uses the system's names. Before the run, the student checks in the AWS console which `dsp-ocr-*` queues exist and how many messages `dsp-ocr-input` holds. After the run, that no `dsp-ocr-worker-*`, `dsp-ocr-results-*` or `dsp-ocr-response-*` queue is left, and no object under `tasks/`. Added by the student: a last task records in the console what is left by design, the shared input queue `dsp-ocr-input` and the bucket, and asks the student whether to delete them. No component and no task deletes them on its own: until the cleanup script exists (item 11), they are deleted only by the student's answer.
- Why: exactly what will run on EC2, with no code.
- Options considered and rejected:
  - In addition, an automated test under `-Paws-tests` that runs the client, the manager and a worker in one JVM with the prefix of `AwsTestRun`: follows the rule, but needs a module that depends on `local-app`, `manager` and `worker`, against the four modules of 0009, or test dependencies of `local-app` on `manager` and `worker`, which bring the OCR libraries into the tests of `local-app`; and it runs the classes, not the JARs.
  - A queue name prefix and a bucket as arguments of all three components: changes 0001 (the fixed prefix) and the `system-settings` spec, with an argument of the product that exists only for tests.
- Consequences: the checks are by hand, and the run is not repeatable as a test. What a failed run leaves (the client prints it, 0020) is deleted by hand, with the student's approval.

### P3. Two workers, and `worker-files-n` = 12 (Q3)

- Context: the client and the manager get the same `manager-clients-n` and `worker-files-n`, since the client "launched" the manager (0004). `worker-files-n` has no effect without EC2: the manager checks it and keeps it (0004).
- Decision: two workers; `worker-files-n` = 12 for both clients and the manager, so that m = ceil(24 / 12) = 2 is the number of workers that the formula of 0003 would launch for the sample file.
- Why: two consumers of one worker queue, as on EC2, and a check that no image is lost or doubled between them (0001, 0007).
- Options considered and rejected:
  - One worker: the simplest run, but one consumer only.
- Consequences: two processes with 2 OCR engines each (0021) on the computer. The worker logs no line for an image that succeeded, so the run shows that nothing was lost or doubled, but not how the images were shared between the two workers; showing that would need an info line per image in the worker, a change to the product that this change does not make.

### P4. Two clients in parallel, with `manager-clients-n` = 2 (Q4)

- Context: item 8 of `docs/roadmap.md` includes two clients in parallel; the first request for this change named only the sample file.
- Decision: a second client, client B, runs at the same time as client A, with its own input file (the first 5 lines of the sample) and its own output file. Both clients and the manager have `manager-clients-n` = 2, so that one manager receives both tasks.
- Why: checks what one client cannot: two tasks in the manager at once, in parallel (0022); the results of each going to its own response queue (0001); and that each client's HTML has only its own lines. With `manager-clients-n` = 1 the manager would receive client B's task only after client A's done message (0022), and the two would not run in parallel.
- Options considered and rejected:
  - Not in this change, with the test moved to item 12: the paths of two tasks would first run together on EC2, where a failure is harder to read.
- Consequences: one more input file and one more output to check.

### P5. The run ends with `terminate` from one client, and both tasks must be received first (Q5)

- Context: the manager receives from `dsp-ocr-input` only when it has a free place (0022), and shuts down on a `terminate` sent after its launch, after it finishes the tasks it has (0008, P1 of `manager-core`).
- Decision: client B is run with `terminate`, client A without. Added by the student: the two clients are started together, so that the manager has received both tasks before the `terminate` is sent, and the manager's log is checked for it: both tasks' "started" lines come before the line of the `terminate`.
- Why: tests the shutdown without EC2, and leaves no queue of the manager. If the manager received the `terminate` before client A's task, it would shut down without it, and the task would stay in `dsp-ocr-input` with no manager to receive it; locally there is no safety net (0008, item 10) to notice it, and client A would wait forever.
- Options considered and rejected:
  - No `terminate`, with the manager and the workers stopped by Ctrl+C: the manager's two queues are left and deleted by hand, and the shutdown is not tested.
- Consequences: each worker stops with status 1 when the manager deletes its queues (0021). That is the expected end of a local worker, and must be explained as such. If the log shows the wrong order, the run is stopped and shown to the student.

### P6. The output in `out/`, and a record in `docs/experiments/` (Q6)

- Context: `out/` and every `*.html` except `samples/*.html` are ignored by git.
- Decision: the outputs in `out/local-integration.html` (client A) and `out/local-integration-b.html` (client B), not committed. The record of the run in a new `docs/experiments/local-integration.md`, committed: the date, the values, the run time of each client, the exit statuses, the count of lines that succeeded and that failed, the checks before and after, and what the comparison found.
- Why: the facts of the run are kept for the README of item 12 and for the exam, without a generated file in the repository.
- Options considered and rejected:
  - Committing the output as well, with an exception in `.gitignore`: a generated file that changes with every run, with OCR text of images from third-party sites.
  - Only `out/`, with no record: nothing is left for the README and for the exam.
- Consequences: the output itself is not in the repository; the run is repeated to see it again.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

None. The run checks the existing requirements together, and changes none of them, so `skip_specs: true` is set in `.openspec.yaml`. If the run finds a gap that the student decides to fix, its delta specs are added before it is fixed.

## Impact

- Code: none.
- Documents: `docs/experiments/local-integration.md` (new, P6), `docs/roadmap.md` (item 8), `docs/open-questions.md` (P4).
- AWS: SQS and S3 only, in the region of `config/app.properties`, with the credentials of the standard credentials file. The bucket and `dsp-ocr-input` are created if they do not exist (the client, and the manager for the queue, 0022), and stay (P2).

## Out of scope

- EC2, by any component or task: launching instances, tags, the heartbeat, counting instances, the caps, user-data, the machine image, uploading the JARs to S3. These belong to `ec2-deployment` and `scaling-and-lifecycle` (items 9 and 10).
- Measurements: the time per image, the memory of the worker, the visibility timeout (item 9), and the run with timing for the README (item 12). The run times recorded here are not a measurement.
- Two and three managers in parallel (0015), and two clients on EC2: item 12.
- Failure tests: killing a worker or the manager in the middle of the run, expired credentials.
- The cleanup script (item 11). Deleting `dsp-ocr-input` and the bucket is done only if the student says so at the end of the run (P2).
- Fixing a gap that the run finds, unless the student approves it.
