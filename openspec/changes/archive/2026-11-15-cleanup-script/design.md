# Design

## Context

- See `proposal.md` for the why and the scope. Every answer to Q1–Q9 is recorded in 0008, "The cleanup script", and D3 and D5 below were approved by the student. The Q numbers below point to the question each choice answers. Nothing is open.
- What exists:
  - `common`: `Instances` (`withTagKey`, `withTag`, `terminate`, which never stops; the states that count, every state but `terminated`); `Queues` (`deleteQueue`, `findQueueUrl`; no listing by prefix); `Storage` (`deleteFolder(bucket, prefix)` by pages of 1,000 keys, which fails if a key cannot be deleted; no listing of keys or buckets, no bucket deletion); `AwsClients` (one client per service, the region of the settings, `RetryMode.STANDARD`); `AwsErrors` (expired credentials, a permanent access failure); `Settings.ALLOWED_REGIONS`.
  - In `common`'s tests: `FakeEc2` (terminate to `shutting-down` or `terminated`, records every request; a method it does not implement throws, as the SDK interface's default does), `FakeSqs` (`listQueues`), `FakeS3` (`listBuckets`, `deleteBucket`); `Ec2TestRun` (both regions, the wait for `terminated`, a pause of 10 seconds for up to 5 minutes) and `AwsLeftoversCheck` (looks again every 10 seconds, up to 90 seconds, since SQS may still list a deleted queue for up to 60 seconds). The cleanup reuses their approach, not their test code.
  - `local-app`: `LocalApplication` reads `config/app.properties`, checks the credentials file before any call (0009), and returns 0 on success and 1 on any failure.

## Goals / Non-Goals

**Goals:**

- One run removes everything of the system that 0008 names, and says, truthfully, what is left.
- Nothing is removed before the user has seen it and confirmed it.
- Every rule runs on the fakes first; AWS only confirms it, with the names of a test run, and once on the real system with the student.
- Running the script twice is safe: the second run finds less, or nothing, and acts only on what it finds.

**Non-Goals:**

- Everything in "Out of scope" of the proposal. No change to the client's behavior, the manager or the worker.

## Decisions

### D1. The core is separate from the entry point, and takes its scope (Q1)

- One class does the work (called `Cleanup` here). It gets, for each region, an `Instances`, an `SqsClient` and the region's name; one `S3Client`; a **scope**: the instance selector (product: the tag key `dsp-ocr:role`; a test: the tag `dsp-ocr:test-run=<run ID>`), the queue name prefix (product: `dsp-ocr-`; a test: `dsp-ocr-test-<run ID>`), the bucket whose objects are deleted and which stays (product: the bucket of the settings), and the prefix of the buckets that are deleted whole (product: `dsp-ocr-test-`; a test: `dsp-ocr-test-<run ID>`); a console (D7); and a pause (the tests give one that does not wait).
- The entry point is a second main class in `local-app` (Q1), for example `dsp.ocr.localapp.Cleanup`, run as `java -cp dist/local-app.jar dsp.ocr.localapp.Cleanup [--yes]`. It parses the argument first, then reads the settings, checks the credentials (0009), builds the clients of both regions, as `Ec2TestRun.create` does, with a copy of the settings for each region, and passes the product's scope. The manifest's `Main-Class` stays the client, so `java -jar dist/local-app.jar` is unchanged.
- Why: the AWS tests must never run on the real names (the project's rule for AWS tests; safety rule 4), and a scope given from outside is the way `QueueNames` and `Ec2TestRun` already do it.
- Alternatives: the system's names as constants inside the core (the AWS tests could not run it without touching the real system); a scope from a setting (a new setting, which 0001 rejected for the queue prefix). For the entry point, see 0008, "The cleanup script", Options.

### D2. What `common` gains

- `Queues.urlsWithPrefix(prefix)`: `ListQueues` with `QueueNamePrefix`, through its paginator (a page holds at most 1,000 URLs).
- `Queues.deleteQueueIfExists(url)`: a delete that ignores `QueueDoesNotExist`, since a manager or a worker may delete its queue between the listing and the delete (0008).
- `Storage.keys(bucket, prefix)`: the keys under a prefix (`""` for the whole bucket), through the paginator; `Storage.bucketExists(bucket)`; `Storage.bucketsWithPrefix(prefix)` (`ListBuckets`); `Storage.deleteBucket(bucket)`, used only for test buckets (Q6), after their objects are deleted.
- `Instances` already has what is needed (`withTagKey`, `withTag`, `terminate`).
- Why in `common`: the tests of `common` cover them against the fakes and against AWS, as for every other call.

### D3. The order: instances, then queues, then files, then the report (approved)

- 1. Terminate the instances and wait (D5). 2. Delete the queues. 3. Delete the objects of the bucket, then the test buckets. 4. List again and report (D4, D6).
- Why: a manager that is still running and its workers write to S3 (texts, summary files, logs every 30 seconds, 0024), and a manager that is `pending` creates its two queues when its process starts. Only after every instance is `terminated` can nothing of the system write again, so the queues and the files deleted after that stay deleted.
- After a failed step 1 the later steps still run (Q9); the final report shows anything an instance wrote again.
- Alternatives: see 0008, "The cleanup script", Options.

### D4. The preview and the final report use one inventory

- One method lists the system's items with the scope of D1: the instances in both regions in every state but `terminated` (`withTagKey` or `withTag`), the queues with the prefix in both regions, the objects of the bucket of the settings, and the test buckets with their number of objects. The preview prints it before anything is done; the final report prints it again after the run, with the failures of D8.
- The objects are shown by folder, not by key: each task folder `tasks/<task ID>/`, `jars/` and `logs/`, each with its number of objects. A folder can hold hundreds of texts, and the preview must stay readable. The final report names each object that is left, since there should be none.
- The empty bucket of the settings is not an item (Q5): an empty inventory means "nothing of the system", in the preview (no confirmation is asked, status 0) and in the report (status 0).
- An instance appears with its region, ID, state, role and `Name`; a queue with its region and name.
- Why one method: the report cannot miss a kind of item that the preview showed, and the "nothing is left" of requirement 5 means the same as the preview's "nothing was found".

### D5. Terminating and waiting (approved; Q8)

- Each round, in each region: read the system's instances again; ask to terminate those that are not `shutting-down` (one `TerminateInstances` with all their IDs; the system never has more than 19); if none is left in either region, the step ends; otherwise pause 10 seconds. After 5 minutes, the instances that are not `terminated` are recorded as failures with their state (D8), and the run goes on to step 2.
- Each round reads again, so a worker that a manager launched between the preview and the termination is terminated too, and the output lists every ID it asks to terminate.
- `StopInstances` is never called (0008; safety rule 3). A `stopped` instance is terminated directly.

### D6. The queues, the files, and SQS listing deleted queues

- The queues: every URL that `urlsWithPrefix` gives, in each region, deleted one by one with `deleteQueueIfExists`.
- The files: `Storage.deleteFolder(bucket, "")` is not allowed (its prefix must end with `/`), so the objects are deleted by the top-level folders that `keys` finds (`tasks/`, `jars/`, `logs/`, and any other), and a key at the root of the bucket, if any, by itself. The bucket of the settings is never deleted. A bucket that does not exist is "no files", and is never created.
- The test buckets: for each bucket that `bucketsWithPrefix` finds, its objects are deleted the same way, then the bucket.
- The final report looks at the queues again every 10 seconds, for up to 90 seconds, while a deleted queue is still listed, as `AwsLeftoversCheck` does: SQS may list a deleted queue for up to 60 seconds. Only what is still listed after that is left.

### D7. The console and the arguments (Q2)

- The core prints and reads through an interface with two methods (print a line; read a line, or none at end of input), so the tests give it the answers. The entry point gives one on `System.in` and `System.out`.
- No argument: after the preview, the script asks the user to type `yes`; only exactly `yes` confirms. Any other answer, or end of input (no console), deletes nothing, and the status is 1.
- `--yes`: the preview is printed, and the run goes on without asking.
- Any other argument, or more than one: the usage line, status 1, before the settings and before any call, as the client does with its arguments (spec `local-application`). Every non-zero status of the script is 1, as the client's.

### D8. Failures (Q9)

- Every call goes through the SDK's three attempts (0020).
- Expired credentials stop the run at once with their message and status 1 (0020), since every later call would fail too; no report is attempted, since it would fail too.
- Any other failure after the retries, a permanent access failure included, is recorded with its item and the error's code, and the script goes on with the next item and the next step. At the end, the final report lists every failure, and the status is 1.
- A run that is killed (Ctrl+C) in the middle leaves part of the system; running the script again finds what is left, and removes it.

### D9. Threads and scale

- One thread. The work is a few calls per item, and the system has at most 19 instances and a few queues per client and manager; the only long part is waiting for `terminated`, which no thread would shorten.
- Every listing goes through the SDK's paginator, and the objects are deleted 1,000 keys per call (`Storage.deleteFolder`), so a bucket with many task folders is handled by more calls, not by more memory.

### D10. Testing

- Local, on the fakes, for every requirement of the spec: the arguments and the usage line; the preview changes nothing; `y`, `yes`, end of input and `--yes`; a `running` and a `stopped` instance terminated, an instance without the tag untouched, no stop call; the wait over `shutting-down`, an instance added between the preview and the first round, and the 5 minutes running out (with a pause that does not wait); the order of D3; the queues by prefix, a queue of another name untouched, a queue that disappears in the meantime; every object of the bucket deleted and the bucket kept; a bucket that does not exist; test buckets deleted and named, other buckets untouched; both regions; a failed step that does not stop the others; expired credentials; the final report and the status. The machine image rule: `FakeEc2` throws on any call it does not implement, image and snapshot calls included, and a test checks that a full run makes only the calls `DescribeInstances` and `TerminateInstances` on EC2.
- On AWS, with the names of the run (`AwsTestRun`'s prefix, `Ec2TestRun`'s tag): queues, a bucket with objects under `tasks/`, `jars/` and `logs/`, and a second bucket as a test bucket, created by the test; then the cleanup with the test's scope and `--yes`; its report must be empty and its status 0, the first bucket must still exist and be empty (then the test deletes it), the second must be gone; then `AwsLeftoversCheck`. A second test launches one instance with the run's tag (`Ec2TestRun`, at most one instance), and the cleanup with the run's scope terminates it and waits; `Ec2TestRun.close` then checks both regions.
- The real system, once, with the student at the end of a session: a preview answered with something other than `yes`, then a run with `yes`; the output is recorded in `docs/experiments/cleanup.md`.

## Risks / Trade-offs

- [The shared input queue cannot be created again for 60 seconds after it is deleted (SQS)] → A client started within a minute after the script fails at startup on that queue. The README's "How to run" says to wait a minute after the script.
- [A client that runs during the script creates `dsp-ocr-input` or uploads files again] → The final report shows them, with status 1. The script is meant to run when no client runs (proposal, Out of scope).
- [An instance stays in `shutting-down` longer than 5 minutes] → Reported with its ID and state, status 1; a second run of the script finds it again.
- [The files are deleted although an instance did not end (Q9)] → It may write some again; the final report shows them, status 1, and a second run removes them.
- [Deleting `logs/` loses the only trace of a run] → Accepted in 0008 (Q4): the logs are downloaded by hand before the cleanup; the README says so.
- [A wrong scope in a test would delete the real system] → The product's scope is built only by the entry point; the tests build their scope from `AwsTestRun` and `Ec2TestRun`, which never give the prefix `dsp-ocr-` alone, nor the tag key `dsp-ocr:role`, and a test checks that.
- [The script deletes the shared input queue while a task waits in it] → That task is lost; its client, if still waiting, finds its response queue gone and stops (0020). The script is for the end of a session, when no task should wait.

## Migration Plan

- None in AWS. The README's "How to run" gets the command of the script, the advice to download the logs first, and the minute to wait after it.
