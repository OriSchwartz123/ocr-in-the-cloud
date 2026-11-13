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

- Includes: parsing the input file; creating the new task message; parsing the summary file; generating the HTML with escaping, matching `samples/output-example.html`.
- Depends on decisions: 0005, 0006.
- Adds to capabilities: `local-application`, `storage-layout` (the format of the summary file).
- Close first: none.

## 4. sqs-s3-plumbing

- Includes: creating the bucket and the queues; sending and receiving with long polling; extending the visibility timeout; reading the receive count; the shared receive method that logs and deletes a message that fails to decode, used by every consumer.
- Depends on decisions: 0001, 0006, 0007, 0012.
- Adds to capabilities: `message-protocol` (the queues, the receive method), `storage-layout` (the bucket and the folders), `system-settings` (the queue names).
- Close first: none.

## 5. worker-loop

- Includes: the full worker loop against real SQS and S3, run locally.
- Depends on decisions: 0001, 0007, 0008.
- Adds to capabilities: `worker`.
- Close first: none.

## 6. manager-core

- Includes: receiving tasks only when the manager has free capacity; splitting a task into image tasks; collecting results by line number; building the summary file; sending the done message. Run locally.
- Depends on decisions: 0001, 0003, 0005, 0006, 0007.
- Adds to capabilities: `manager`, `storage-layout` (writing the summary file).
- Close first:
  - "Which threads, and what is the role of each one?" (Manager)

## 7. local-integration

- Includes: all three components together on one machine; two clients in parallel.
- Depends on decisions: none listed.
- Adds to capabilities: none expected; it verifies the existing ones together. A gap that it finds is added to the capability it belongs to.
- Close first: none.

## 8. ec2-deployment

- Includes: tags and heartbeat; launching managers and workers; the global instance cap and the per-manager worker cap; user-data; JARs in S3; our own machine image (AMI) with Java 17; shutdown from inside set to terminate.
- Depends on decisions: 0002, 0003, 0009, 0010, 0014.
- Adds to capabilities: `instance-management`, `storage-layout` (the `jars` folder), `system-settings` (the launch arguments in user-data).
- Close first:
  - "The source of `eng.traineddata` for the worker: in the machine image, or downloaded from S3 on every startup. And which version: `tessdata`, `tessdata_fast` or `tessdata_best` (on Windows `tessdata` was tested, on Linux the file from the Ubuntu package; the two gave different texts, `docs/experiments/ocr-comparison.md`)." (Worker)

## 9. scaling-and-lifecycle

- Includes: scale-down with hysteresis; manager shutdown with no clients; `terminate` via tags and message; recovery from a manager crash; a worker that terminates itself; the client's safety net.
- Depends on decisions: 0003, 0008.
- Adds to capabilities: `instance-management` (scale-down), `lifecycle-and-cleanup`.
- Close first:
  - "The hysteresis values — threshold, time and margin." (Parameters)
  - "How often the client's safety net checks." (Parameters)

## 10. cleanup-script

- Includes: cleanup at the end of a session — instances, queues and S3. Also run between versions, before uploading new JARs, so that components of different versions never run together (0012).
- Depends on decisions: 0008, 0012.
- Adds to capabilities: `lifecycle-and-cleanup`.
- Close first:
  - "What exactly the cleanup script does." (Infrastructure)

## 11. readme-and-measurement

- Includes: the README with all mandatory sections; a run on the sample input file with timing; the improvements from `docs/improvements.md`. In addition, two README sections:
  - "OCR library choice": what was tested, how, the results from Windows and from Linux, and why bytedeco was chosen (`docs/experiments/ocr-comparison.md`, 0010).
  - "AWS Academy environment check" (`docs/experiments/aws-environment-test.md`).
- Depends on decisions: 0010.
- Adds to capabilities: none; documentation and measurement only.
- Close first:
  - "Measuring the run time on the sample file." (Testing and submission)
