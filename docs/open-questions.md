# Open questions

Questions that are still open. A change in OpenSpec states which item here it closes, if any. Terms follow `docs/glossary.md`.

## Ask in class

- A cap of 9 in one region, or deployment across two regions?

## Verify in the lab or in the documentation

- The size limit of an SQS message.
- A limit on the number of queues in the account.
- How quickly a tag update becomes visible to everyone.
- The error code that SQS and S3 return for expired credentials (expected: `ExpiredToken`), so that the client can recognize it (0020). Moved from `sqs-s3-plumbing` (task 8.3) to `client-aws-wiring` (`docs/roadmap.md`, item 5): the check could not be done, because the credentials of the profile `expired-check` were still valid.
  - Checked again on 2026-11-14, after `worker-loop`: `ExpiredCredentialsAwsTest` with `AWS_PROFILE=expired-check` still got valid answers from SQS (`ListQueues`) and S3 (`ListBuckets`). Task 11.2 of `client-aws-wiring` is moved here, and the procedure stays that of its text: run `ExpiredCredentialsAwsTest` first (read-only), and `ClientExpiredCredentialsAwsTest` only once the first shows an error, because with valid credentials the second creates a bucket and queues. Record the codes in `docs/experiments/aws-environment-test.md`, update `AwsErrors.EXPIRED_CREDENTIALS_CODES` and 0020 if the code is not `ExpiredToken`, and then ask the student to delete the profile `expired-check` from the credentials file. The profile stays in the file until then.

## Manager

- Turn on "Allow tags in instance metadata", so that the manager reads its "marked for shutdown" tag without a call to EC2? It is off by default (`docs/experiments/aws-environment-test.md`).

## Worker

- The source of `eng.traineddata` for the worker: in the machine image, or downloaded from S3 on every startup. And which version: `tessdata`, `tessdata_fast` or `tessdata_best` (on Windows `tessdata` was tested, on Linux the file from the Ubuntu package; the two gave different texts, `docs/experiments/ocr-comparison.md`).
- The CPU credit mode of t3 instances: the default (unlimited mode) allows use above the baseline at extra cost, and OCR loads the CPU for a long time. Verified that standard mode can be set when launching a t3 instance (`docs/experiments/aws-environment-test.md`). Still open: standard mode, t2, or keeping the default — together with choosing the worker's instance type.
- Links on `barcodesoft.com` always fail with the transient error `IOException: Stream N cancelled` and end as `failed after 3 attempts` (found in `local-integration`, `docs/experiments/local-integration.md`; 3 of the 24 links of the sample, and 2 distinct images). The error is an HTTP/2 error: "Stream N cancelled" is a stream of an HTTP/2 connection, so the worker's HTTP client talked HTTP/2 to the server, and the server cancelled the stream. Not checked why, or whether the image is also unavailable over HTTP/1.1. Options: (a) leave it: the output is correct by 0007 and 0013, an unavailable image is an error line, and the cost is 3 receives for each such link; (b) check it first with a spike, with `curl` and with the worker's HTTP client against the link, recorded in `docs/experiments/`, then decide; (c) set the worker's `HttpClient` to HTTP/1.1 only: a change to the worker's downloader (`ImageDownloader`), which may avoid the cancelled streams, at the cost of HTTP/2 for every other server, and which (b) can test first; (d) classify it as a permanent error: a change to 0013 and to the worker, which saves the 3 receives but hides a failure that may be temporary elsewhere. Not decided: the student decides after (b) or without it.
- What user-data does after the worker process exits. A worker exits with status 1 on a failure that will not change: a missing queue, expired credentials or a permanent access failure (0021). Shut down the instance, so that it terminates (0008), or leave it running for the manager to terminate. For `ec2-deployment`.

## Local application

- An input path with characters that are not allowed on Windows throws an uncaught exception in `LocalAppArguments` (`Path.of` throws `InvalidPathException`). To fix: make it a normal argument error, as `local-app-local` already does for `outputFileName`. This is code from `project-skeleton`.

## Parameters

- The hysteresis values — threshold, time and margin.
- How long a manager stays with no clients before it shuts down. The same idea as the hysteresis: do not shut down immediately, because a new client may arrive a moment later.
- How often the client's safety net checks.
- The final visibility timeout value for the worker queue, after measurement in `ec2-deployment` on the chosen instance type, together with the size limits of 0013 and the number of worker threads of 0021 (`worker-loop` proposal, P1).

## Infrastructure

- What exactly the cleanup script does.

## Testing and submission

- Local testing of each component.
- Testing two clients in parallel on EC2, and 2 and 3 managers in parallel (0015). Two clients in parallel on one computer is in `local-integration` (P4 of its proposal).
- Measuring the run time on the sample file.
- Verifying that no instance or file is left.
- Phrasing the scalability for the README.
