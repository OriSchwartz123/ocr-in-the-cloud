# Design

## Context

- See proposal.md, "Why". Every piece of the run exists and is tested: the client's run against SQS and S3 (`client-aws-wiring`), the worker loop (`worker-loop`) and the manager (`manager-core`). Each AWS test played the missing components itself.
- What a local run needs, as the code stands:
  - The client reads `config/app.properties` relative to the working directory, so it is run from the repository root, and its credentials come only from the standard credentials file (0009).
  - The manager and the worker read no settings file: the six settings come as `key=value` arguments (0011), with `credentials=profile` for the credentials file (0009). The values of `config/app.properties` are non-secret, so they may appear in a command line.
  - The manager logs one startup line with its ID, its launch time and the URLs of the shared input queue, its worker queue and its results queue.
  - The worker needs `ocr.tessdata` (0014): the `tessdata` folder of the repository, which holds `eng.traineddata` and is ignored by git. OCR runs on Windows with no installation (0010).
  - The worker never exits with status 0: it stops with status 1 when one of its queues is missing (0021).
- There is no AWS CLI on this computer. A check of what is in AWS is done in the AWS console, or by code.
- The sample output `samples/output-example.html` was made from other images ("3D Text", "PEACE"), not from the links of `samples/input-example.txt`. The comparison is of the structure of the page, not of its content.

## Goals / Non-Goals

**Goals:**
- The three JARs, as built, run together on the computer against the real SQS and S3, and the client writes an HTML file for the sample file.
- Every expected end is seen: the client's exit status, the manager's shutdown, the workers' stop, and what is left in AWS.

**Non-Goals:**
- No change to the product. A gap is recorded and decided by the student (proposal, "What Changes").
- No measurement (items 9 and 12) and no failure test.

## Decisions

Every choice below that has no decision in `docs/decisions/` is a process decision of the student, recorded in the proposal as P1–P6; the section names it, and the rejected options are there.

### D1. Each component is run from its JAR, from the repository root

- The JARs of `mvnw.cmd clean verify`, not the classes from the IDE: the JAR is what `ec2-deployment` uploads, so a fault of the packaging (a missing service file, a missing native library of OCR) is found here and not on EC2 (spec `build-and-packaging`).
- From the repository root: the client finds `config/app.properties` there, and the worker's `ocr.tessdata` is an absolute path to `tessdata`.
- Each component in its own terminal, so that each log is read apart and each exit status is seen (P1).
- Rejected: running the main classes from the IDE: it tests no JAR, and an IDE run configuration must not hold credentials (CLAUDE.md, Safety); it adds nothing that the JAR does not give.

### D2. The order of starting, and how the worker gets the URLs (P1)

1. The manager, with `manager.clients.n` and `worker.files.n` equal to the client's values (0004). It creates `dsp-ocr-input` if it does not exist (0022), then its worker queue and results queue (0001), and logs their URLs.
2. Each worker, with the two URLs copied from that line as `queue.worker` and `queue.results` (0011). A worker started before the manager has no URL to get.
3. The two clients, together. The client creates the bucket and `dsp-ocr-input` if they do not exist, and the manager has already created the queue, so neither order of the two creations matters (0022).
- Alternatives: P1 of the proposal, with the reasons there.

### D3. The values (P3, P4)

- One manager; two workers; two clients started together, from two terminals, one right after the other: client A with `samples/input-example.txt`, client B with a second input file of the first 5 lines of the sample, written to `out/`; both with `manager-clients-n` = 2 and `worker-files-n` = 12, and the manager with the same.
- Why 2 for `manager-clients-n`: with 1, the manager receives client B's task only after client A's done message (0022, "free capacity"), and the two tasks would not run in parallel.
- Why 12 for `worker-files-n`: ceil(24 / 12) = 2, the number of workers that the formula of 0003 would want for the sample; no code uses it here (0004).
- Alternatives: P3 and P4 of the proposal.

### D4. How the run ends (P5)

- Client B is run with `terminate`, client A without. The manager receives from `dsp-ocr-input` only when it has a free place (0022), so the `terminate` is received only after one of the two tasks has finished, and the other is still active. Since both tasks were received before either finished (D3), a `terminate` sent after the manager's launch starts the shutdown: no new task is received, both active tasks finish up to their done messages, then the manager deletes its worker queue and results queue and exits with status 0 (0008, P1 of `manager-core`).
- Each worker then gets a missing queue, logs "the worker stops" with the reason, and exits with status 1 (0021). This is the expected end, since only `scaling-and-lifecycle` terminates the workers (item 10).
- If a task is not yet received when the `terminate` is received (the clients were not started together, against D3), the manager shuts down without it, and the task stays in `dsp-ocr-input` with no manager. Locally there is no safety net (0008, item 10) to notice it, so its client waits forever. Starting the two clients together prevents this, and the manager's log proves it: the lines `task <A> started` and `task <B> started` both come before the line `a terminate message of client <B> was sent at`. If they do not, the run is stopped by hand and shown to the student; the client that waits is stopped, and its response queue and task folder are deleted by hand with the student's approval (P5).
- Alternative: P5 of the proposal.

### D5. The names, and the checks before and after the run (P2)

- The run uses the system's names: the prefix `dsp-ocr` and the bucket of `config/app.properties`, since those are what the JARs use and nothing else is configurable (0001).
- Before the run, in the AWS console, in the region of the settings: the `dsp-ocr-*` queues, and the number of messages in `dsp-ocr-input`.
  - A message left in `dsp-ocr-input` by an earlier run is handled by the rules that exist: a `terminate` sent before the manager's launch is deleted and ignored (0008); a new task whose response queue is gone ends with its task folder and task message deleted (0022); one whose input file is gone ends with a done message with an error (0022). Either is logged by the manager, and must be told apart from the tasks of this run by its task ID.
  - A `dsp-ocr-worker-*` or `dsp-ocr-results-*` queue of an earlier manager that did not shut down is not touched by this run; it is noted, and deleted by hand with the student's approval.
- After the run: no `dsp-ocr-worker-*`, `dsp-ocr-results-*` or `dsp-ocr-response-*` queue of this run, and no object under `tasks/<task ID>/` of either task. SQS may list a deleted queue for up to 60 seconds (`AwsLeftoversCheck`), so the check is made after that.
- What stays, by design: `dsp-ocr-input` and the bucket (0022; the cleanup script, item 11). The last task records in the console that they are there, and asks the student whether to delete them; no component and no task deletes them on its own (P2).
- This does not follow the rule of a prefix unique to each run, which is written for automated tests: the run is a run of the product, not a test (P2, with the rejected options).

### D6. The output and the record (P6)

- The client of the sample writes `out/local-integration.html`, client B `out/local-integration-b.html`; `out/` is created by hand first, since the client checks that the output's folder exists and does not create it (0019).
- The record of the run goes to `docs/experiments/local-integration.md`: the date, the commit, the region, the command lines without the values of the settings, the values of D3, the time from start to exit of each client, the exit statuses, the number of lines with a text and with an error in each output, the checks of D5, and the student's result of the comparison.
- The comparison is the student's, in a browser: the same structure as `samples/output-example.html` (a `<p>` per line, the image then its text; a failed line as the link and a short description, 0018), every one of the 24 lines in order of the input file, and the duplicate links each on its own line (0005). The content of the texts is not compared with the sample, which has other images (Context).

### D7. Failures during the run

The rule of CLAUDE.md applies: when a step against AWS fails, the run stops, and the error is shown to the student; nothing is fixed without the student.

- A link that does not answer, or answers with something that is not an image: an error line with the link and a short description (0013, 0018). Not a failure of the run: many of the sample's links are from 2009 and may be gone.
- A worker that stops early: the log gives the reason (0021). Its messages in process return to the worker queue by their visibility timeout (0007), and the other worker takes them; the run goes on with one worker.
- The manager stops with status 1: its log gives the reason (0022). The task messages return to `dsp-ocr-input` by their visibility timeout (0007); the clients keep waiting. The run is stopped by hand, and what is left is listed for the student.
- A client exits with status 1: it prints what it left in AWS (0020).
- Expired credentials (the lab session ended): every component stops with a message that says so (0020, 0021, 0022). A new session, and the run again from the start.
- Broken communication (the computer's network): the SDK's three attempts (0020), then each component's rule for a call that may succeed later: a pause of 20 seconds and another round (0020, 0021, 0022).

### D8. Threads and scale in this run

- No new thread. The manager: an input thread, a results thread, a pool of min(2, 4) = 2 threads keyed by the task ID, and the extender's scheduler (0022). Each worker: 2 processing threads, each with its OCR engine, and the extender's scheduler (0021). So at most 4 images are processed at once, and the two tasks progress in parallel.
- The scale of the run is small on purpose: 29 links, two tasks. It checks the paths together, not their capacity; capacity is measured on EC2 (items 9 and 12).

## Risks / Trade-offs

- [Many of the sample's links are dead, so the output is mostly error lines] → that is a correct output (assignment: `<input link> <short exception description>`); the record counts the lines of each kind, and if no line has a text, one link known to work is added to client B's file, with the student's approval.
- [A message of an earlier run in `dsp-ocr-input` is processed by this manager] → the check before the run (D5), and the task ID in every log line tells the runs apart.
- [Copying a URL by hand into the worker's command line goes wrong] → the worker stops at once with a missing queue (0021), and is started again with the right URL; no message is lost, since the worker received nothing.
- [A worker logs nothing for an image that succeeded, only for a transient error, a receipt handle race and its stop, so the run cannot show how the images were shared between the two workers] → what the run does show is that nothing was lost or doubled: each line appears exactly once in each output. A log line per image would be a change to the worker, and is not made without the student (proposal, P3).
- [The run is not repeatable as a test, and its checks are by hand] → the student's choice, with the automated test as a rejected option (proposal, P2).
- [The manager receives the `terminate` before one of the two tasks] → the clients are started together, and the manager's log is checked (D4, P5).
- [The lab session ends in the middle of the run] → the run takes minutes; started at the beginning of a session.

## Migration Plan

- Nothing to deploy and nothing to roll back: no code changes. What a failed run leaves in AWS is listed by the client (0020) and by the check of D5, and deleted by hand with the student's approval.
