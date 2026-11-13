# Open questions

Questions that are still open. A change in OpenSpec states which item here it closes, if any. Terms follow `docs/glossary.md`.

## Ask in class

- Are several managers in parallel allowed?
- A cap of 9 in one region, or deployment across two regions?
- The policy on using AI tools.

## Verify in the lab or in the documentation

- The size limit of an SQS message.
- A limit on the number of queues in the account.
- How quickly a tag update becomes visible to everyone.

## Manager

- Which threads, and what is the role of each one?
- Turn on "Allow tags in instance metadata", so that the manager reads its "marked for shutdown" tag without a call to EC2? It is off by default (`docs/experiments/aws-environment-test.md`).

## Worker

- The source of `eng.traineddata` for the worker: in the machine image, or downloaded from S3 on every startup. And which version: `tessdata`, `tessdata_fast` or `tessdata_best` (on Windows `tessdata` was tested, on Linux the file from the Ubuntu package; the two gave different texts, `docs/experiments/ocr-comparison.md`).
- Is one bytedeco `TessBaseAPI` instance safe to use from several threads, or is one engine per thread needed?
- Error classification — the exact list of permanent errors and transient errors, to be set according to the OCR experiment (the handling of each type, and the default for an exception on neither list, are decided in 0007).
- How many images in parallel, and on which instance type?
- The CPU credit mode of t3 instances: the default (unlimited mode) allows use above the baseline at extra cost, and OCR loads the CPU for a long time. Verified that standard mode can be set when launching a t3 instance (`docs/experiments/aws-environment-test.md`). Still open: standard mode, t2, or keeping the default — together with choosing the worker's instance type.
- A worker that is stuck and not dead.

## Local application

- A client that crashed midway — can it resume?

## Parameters

- The hysteresis values — threshold, time and margin.
- How long a manager stays with no clients before it shuts down. The same idea as the hysteresis: do not shut down immediately, because a new client may arrive a moment later.
- How often the client's safety net checks.
- The final visibility timeout value for the worker queue, after measurement.

## Infrastructure

- Global namespace versus Account Regional namespace for the S3 bucket. The experiment used Global namespace; the effect of the new option on names and on access from the code was not checked (`docs/experiments/aws-environment-test.md`).
- Retries on network failures.
- What happens when the local application's credentials expire in the middle of a run.
- What exactly the cleanup script does.

## Testing and submission

- Local testing of each component.
- Testing two clients in parallel.
- Measuring the run time on the sample file.
- Verifying that no instance or file is left.
- Phrasing the scalability for the README.
