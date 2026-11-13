# Suggested order of OpenSpec changes

Based on the assignment's recommended order (p. 5): each component locally, then together locally, then on AWS. A suggestion, not a decision – may be changed.

Terms follow `docs/glossary.md`. "Close first" items are quoted from `docs/open-questions.md`, with their section in parentheses.

## 1. project-skeleton

- Includes: the multi-module Maven project (`common`, `local-app`, `manager`, `worker`); the message classes and JSON serialization in `common`; configuration loading; the Maven Wrapper, so that the project can be built without installing Maven.
- Depends on decisions: 0005, 0009.
- Close first: none.

## 2. worker-ocr-local

- Includes: OCR of a single image from a link; error classification; no AWS.
- Depends on decisions: 0005, 0007, 0010.
- Close first:
  - "Error classification — the exact list of permanent errors and transient errors, to be set according to the OCR experiment (the handling of each type, and the default for an exception on neither list, are decided in 0007)." (Worker)

## 3. local-app-local

- Includes: parsing the input file; creating the new task message; parsing the summary file; generating the HTML with escaping, matching `samples/output-example.html`.
- Depends on decisions: 0005, 0006.
- Close first: none.

## 4. sqs-s3-plumbing

- Includes: creating the bucket and the queues; sending and receiving with long polling; extending the visibility timeout; reading the receive count; the shared receive method that logs and deletes a message that fails to decode, used by every consumer.
- Depends on decisions: 0001, 0006, 0007, 0012.
- Close first: none.

## 5. worker-loop

- Includes: the full worker loop against real SQS and S3, run locally.
- Depends on decisions: 0001, 0007, 0008.
- Close first: none.

## 6. manager-core

- Includes: receiving tasks only when the manager has free capacity; splitting a task into image tasks; collecting results by line number; building the summary file; sending the done message. Run locally.
- Depends on decisions: 0001, 0003, 0005, 0006, 0007.
- Close first:
  - "Which threads, and what is the role of each one?" (Manager)

## 7. local-integration

- Includes: all three components together on one machine; two clients in parallel.
- Depends on decisions: none listed.
- Close first: none.

## 8. ec2-deployment

- Includes: tags and heartbeat; launching managers and workers; the global instance cap and the per-manager worker cap; user-data; JARs in S3; our own machine image (AMI) with Java 17; shutdown from inside set to terminate.
- Depends on decisions: 0002, 0003, 0009, 0010.
- Close first:
  - "The source of `eng.traineddata` for the worker: in the machine image, or downloaded from S3 on every startup. And which version: `tessdata`, `tessdata_fast` or `tessdata_best` (on Windows `tessdata` was tested, on Linux the file from the Ubuntu package; the two gave different texts, `docs/experiments/ocr-comparison.md`)." (Worker)

## 9. scaling-and-lifecycle

- Includes: scale-down with hysteresis; manager shutdown with no clients; `terminate` via tags and message; recovery from a manager crash; a worker that terminates itself; the client's safety net.
- Depends on decisions: 0003, 0008.
- Close first:
  - "The hysteresis values — threshold, time and margin." (Parameters)
  - "How often the client's safety net checks." (Parameters)

## 10. cleanup-script

- Includes: cleanup at the end of a session — instances, queues and S3. Also run between versions, before uploading new JARs, so that components of different versions never run together (0012).
- Depends on decisions: 0008, 0012.
- Close first:
  - "What exactly the cleanup script does." (Infrastructure)

## 11. readme-and-measurement

- Includes: the README with all mandatory sections; a run on the sample input file with timing; the improvements from `docs/improvements.md`. In addition, two README sections:
  - "OCR library choice": what was tested, how, the results from Windows and from Linux, and why bytedeco was chosen (`docs/experiments/ocr-comparison.md`, 0010).
  - "AWS Academy environment check" (`docs/experiments/aws-environment-test.md`).
- Depends on decisions: 0010.
- Close first:
  - "Measuring the run time on the sample file." (Testing and submission)
