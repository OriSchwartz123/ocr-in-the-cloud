# Open questions

Questions that are still open. A change in OpenSpec states which item here it closes, if any. Terms follow `docs/glossary.md`.

## Ask in class

- A cap of 9 in one region, or deployment across two regions?

## Verify in the lab or in the documentation

- The size limit of an SQS message.
- A limit on the number of queues in the account.
- How quickly a tag update becomes visible to everyone.

## Manager

- Turn on "Allow tags in instance metadata", so that the manager reads its "marked for shutdown" tag without a call to EC2? It is off by default (`docs/experiments/aws-environment-test.md`).

## Worker

- The worker's instance type: chosen after the measurement of `ec2-deployment` on `micro` and `small` (P3 of its proposal). The credit mode is decided: standard for every t3 instance (0024).
- Links on `barcodesoft.com` always fail with the transient error `IOException: Stream N cancelled` and end as `failed after 3 attempts` (found in `local-integration`, `docs/experiments/local-integration.md`; 3 of the 24 links of the sample, and 2 distinct images). The error is an HTTP/2 error: "Stream N cancelled" is a stream of an HTTP/2 connection, so the worker's HTTP client talked HTTP/2 to the server, and the server cancelled the stream. Not checked why, or whether the image is also unavailable over HTTP/1.1. Options: (a) leave it: the output is correct by 0007 and 0013, an unavailable image is an error line, and the cost is 3 receives for each such link; (b) check it first with a spike, with `curl` and with the worker's HTTP client against the link, recorded in `docs/experiments/`, then decide; (c) set the worker's `HttpClient` to HTTP/1.1 only: a change to the worker's downloader (`ImageDownloader`), which may avoid the cancelled streams, at the cost of HTTP/2 for every other server, and which (b) can test first; (d) classify it as a permanent error: a change to 0013 and to the worker, which saves the 3 receives but hides a failure that may be temporary elsewhere. Not decided: the student decides after (b) or without it.
  - Chosen in `ec2-deployment` (P5 of its proposal): (b) first, with `curl` from the student's computer. The decision between (a), (c) and (d) follows its result.
  - The check is done (2026-11-15, `docs/experiments/barcodesoft-http2.md`); the decision is the student's and is not made. `curl` on this computer has no HTTP/2, so the check used the JDK's `HttpClient`. Found: the server answers a clean `404` over HTTP/1.1 and over HTTP/2 (the images no longer exist; `http` redirects to `https`, where the server speaks HTTP/2). The `Stream N cancelled` is the worker's own cancel: in `ImageDownloader`, for a status other than 200 the subscriber calls `cancel()`, and over HTTP/2 the client's `IOException` reaches the future before the worker's error, so the 404 is classified as transient. Reproduced alone: 10 of 10 over HTTP/2, 0 of 10 over HTTP/1.1, and not on a server with no HTTP/2. So "the server cancelled the stream" above is not what was found. Options now: (a) leave it; (c) HTTP/1.1 only; (d) a permanent error (no support in the findings); (e) new: fix the handler so the status is not lost (discard the small body instead of cancelling), which keeps HTTP/2 but needs a test with an HTTP/2 server. The same pattern is used for `Content-Length` above the limit, which would give the same error on an HTTP/2 server (not tested).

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
