# Open questions

Questions that are still open. A change in OpenSpec states which item here it closes, if any. Terms follow `docs/glossary.md`.

## Ask in class

- A cap of 9 in one region, or deployment across two regions?

## Verify in the lab or in the documentation

- The size limit of an SQS message.
- A limit on the number of queues in the account.
- How quickly a tag update becomes visible to everyone.

## Manager

- Which threads, and what is the role of each one?
- Turn on "Allow tags in instance metadata", so that the manager reads its "marked for shutdown" tag without a call to EC2? It is off by default (`docs/experiments/aws-environment-test.md`).

## Worker

- The source of `eng.traineddata` for the worker: in the machine image, or downloaded from S3 on every startup. And which version: `tessdata`, `tessdata_fast` or `tessdata_best` (on Windows `tessdata` was tested, on Linux the file from the Ubuntu package; the two gave different texts, `docs/experiments/ocr-comparison.md`).
- Is one bytedeco `TessBaseAPI` instance safe to use from several threads, or is one engine per thread needed? Does not arise if the direction in "How many images in parallel" is adopted (an engine per thread).
- How many images in parallel, and on which instance type? Direction: several identical threads in a worker, each with its own loop and its own OCR engine. Why: the global instance cap of 9 limits the number of workers, so more work per worker is the main way to process more images at the same time; and a slow download, of up to 30 seconds (0013), stalls only its own thread and not the whole worker. Limits: 2 vCPUs in t3 instances, the CPU credits, and about 125 MB of memory per engine (in the experiment, the RSS of the whole process with one engine was about 123 MB; the cost of each additional engine was not measured). The number of threads will be set by measurement in `worker-loop`. An engine per thread also answers the question whether one `TessBaseAPI` is safe to use from several threads: no engine is shared, so the question does not arise.
- The CPU credit mode of t3 instances: the default (unlimited mode) allows use above the baseline at extra cost, and OCR loads the CPU for a long time. Verified that standard mode can be set when launching a t3 instance (`docs/experiments/aws-environment-test.md`). Still open: standard mode, t2, or keeping the default — together with choosing the worker's instance type.
- A worker that is stuck and not dead.

## Local application

- A client that crashed midway — can it resume?
- An input path with characters that are not allowed on Windows throws an uncaught exception in `LocalAppArguments` (`Path.of` throws `InvalidPathException`). To fix: make it a normal argument error, as `local-app-local` already does for `outputFileName`. This is code from `project-skeleton`.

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
- Testing two clients in parallel, and 2 and 3 managers in parallel (0015).
- Measuring the run time on the sample file.
- Verifying that no instance or file is left.
- Phrasing the scalability for the README.

## manager-core

- Blank lines and a final line break in the input file: does a blank line get a line number and an image task (and so an error line in the output), or is it skipped; and is the empty "line" after a final line break ignored? `samples/input-example.txt` ends with a line break, so a naive split gives an empty 25th line. Decided together with what happens to an input file with no links (0019).
- Should a summary line (0017), and the OCR result it is copied from, reject on creation a link or an error description that cannot be written as UTF-8 (an unpaired surrogate), so that the manager can never write such a summary line? `fix-summary-errors` rejects it only when the client reads the summary (`SummaryException`), which does not change 0017's list of validations. Moving the check into the records would add a validation to 0017 and 0005 and change the manager's side too. The only source of such a character is the input file, so the decision is tied to how the manager decodes the input file in `manager-core`: a strict decoding, as in 0018 (invalid bytes are reported and never replaced), would prevent the character from entering at all. To decide in `manager-core`.

## worker-loop

- Add tests for conditions the worker code classifies but no test covers? From `worker-ocr-local`: a temporary file that cannot be created, an interrupted download, a closed engine, and a downloaded file whose size cannot be read (all transient). They match the default rule "an exception on neither list is a transient error" (0007). The null link (permanent `invalid link`, as "a link that is not a valid URI") already has a test. These conditions are not named in `openspec/specs/worker/spec.md`.

## sqs-s3-plumbing

- What does the client do when building the HTML fails? 0007 says the done message is deleted only after the HTML is built, so after a failure it stays in the queue. Not decided: whether the response queue and the task folder are deleted, which exit status is used, and whether a `SummaryException` (the summary is broken) is handled differently from an `IOException` (the HTML could not be written). The exceptions that can leave `HtmlOutput.build` are listed in the archived `local-app-local` design.md, section "Errors leaving `HtmlOutput.build`". Related: "A client that crashed midway — can it resume?" (Local application).
