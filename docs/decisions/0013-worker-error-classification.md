# 0013 — Worker error classification

- Status: accepted

## Context

0007 decides what the worker does with each type of error: on a permanent error it sends an error result and deletes the message; on a transient error it sends nothing and releases the message by setting its visibility timeout to 0; an exception that is on neither list is treated as a transient error; and after 3 receives the worker sends the error result "failed after 3 attempts". 0007 also decides that the worker checks the image size before OCR. It leaves open the exact list of errors of each type, to be set according to the OCR experiment, and does not set a size limit.

The experiment (`docs/experiments/ocr-comparison.md`) found two kinds of download failure in the sample input file: `HTTP 404` (9 of 24 lines) and `ConnectException` (3 of 24 lines). Checked on 2026-11-13: the link that gave `ConnectException`, on `files.microscan.com`, fails because the host name does not exist in DNS ("DNS name does not exist"), not because a server refuses to answer. The Java `HttpClient` reports a host name that does not exist as a `ConnectException` whose cause is `UnresolvedAddressException`.

### Measuring the size limits

- The decision below says that the size limits are measured again in `ec2-deployment`, on the chosen instance type. A worker downloads an image over HTTP, so an image at a limit must be served from somewhere: a presigned S3 URL in an image task would carry a session token, a credential in a message (assignment p. 8). Raised in Q20 of the `ec2-deployment` proposal.

### A rejected response on an HTTP/2 stream

- `barcodesoft.com` redirects its `http` links to `https`, where the server speaks HTTP/2 and answers `404`. The worker ended these links as `failed after 3 attempts`, after three receives that each gave `TransientError[IOException: Stream N cancelled]` (found in `local-integration`, `docs/open-questions.md`). The experiment of `ec2-deployment`, task 9.1 (`docs/experiments/barcodesoft-http2.md`), found that the server does not cancel the stream: the downloader's own cancel does. For a response that it rejects (a status other than 200, a `Content-Length` above the limit), the downloader cancels the body; on an HTTP/2 stream that is a `RST_STREAM`, and the client's own `IOException` reaches the caller before the downloader's error, so the `404` was read as a transient error. The same would have happened to a body that passes the limit while it is read. 10 of 10 over HTTP/2, 0 of 10 over HTTP/1.1.

## Decision

- The worker downloads the image with the Java `HttpClient`: a connect timeout of 15 seconds and a timeout of 30 seconds for the whole request, the values used in the experiment. It follows redirects, except from `https` to `http`.
- Image size limits, checked before OCR:
  - At most 10 MB. Checked from `Content-Length` before the body is read, and again while it is read, because `Content-Length` may be missing or wrong.
  - At most 25 million pixels (width × height), read from the header of the image file before the image is decoded.
  - These values are a starting point. They will be measured again in the `ec2-deployment` change, on the chosen instance type, together with the visibility timeout of the worker queue (moved from `worker-loop`, P1 of its proposal).
- Permanent errors. The error description is the short text in parentheses:
  - The link is not a valid URI, has no host, or its scheme is not `http` or `https` ("invalid link").
  - The host name does not exist: a `ConnectException` (or any exception) whose cause chain contains `UnresolvedAddressException` or `UnknownHostException` ("host not found").
  - HTTP status 404, and every other 4xx status except 408 and 429, for example 400, 401, 403 (no permission) and 410 ("HTTP <status>").
  - Any other status that is not 200 and is not on the list of transient errors, for example 204, or a 3xx status left after following redirects ("HTTP <status>").
  - An empty body, or a file that Leptonica cannot read as an image, for example an HTML page returned with status 200, an SVG file or a damaged file ("not an image").
  - An image larger than one of the size limits ("image too large: <size>, limit <limit>").
  - Tesseract fails on the content: it returns no text at all, as opposed to an empty text ("OCR failed").
- Transient errors. No error result is sent, so they have no error description; the worker logs them:
  - Any other `ConnectException`: a server that refuses the connection, or no route to it.
  - A timeout: `HttpConnectTimeoutException` (connect) or `HttpTimeoutException` (the whole request).
  - A connection lost in the middle: an `IOException` while the body is read, for example `Connection reset` or `EOFException`.
  - HTTP status 5xx (a server error), 408 (a timeout on the server side) and 429 (too many requests).
  - An out-of-memory error during the download or the OCR.
- On neither list, and therefore transient by 0007: a TLS failure (`SSLHandshakeException`), a failure to write the temporary file to the local disk, and any other exception.
- Not an error of an image: if `eng.traineddata` is missing or Tesseract cannot be initialized, the worker stops at startup, before it receives any message.
- An image in which OCR succeeds but finds no text is a success with an empty text, not an error.
- The worker does not retry inside itself. The only retry is through SQS, as decided in 0007.

### Measuring the size limits

- The size limits are measured on the student's computer, with the test server of the worker's tests serving images at each limit. On EC2 only the time per image and the memory are measured, with the links of the sample input file.
- This is a limitation: the limits are not measured on the instance type that runs the worker.

### A rejected response on an HTTP/2 stream

- When the downloader rejects a response (a status other than 200, a `Content-Length` above the limit, or a body that passes the limit), it reports its own rejection (`HTTP 404`, `image too large: more than 10 MB`), whatever exception the client's future carries after the cancel. The rejection is recorded before the body is cancelled, and the caller of `download` prefers it. The classification above is unchanged: the same answer on HTTP/1.1 and on HTTP/2.
- The worker's `HttpClient` stays as it is (HTTP/2 where the server offers it, HTTP/1.1 otherwise). The student chose this option (e) of the open question, after the check of task 9.1.

## Why

- `HTTP 404`, invalid link, not an image, OCR failed: the same request gives the same answer every time, so another attempt is wasted. These are the examples of permanent errors in 0007.
- Host not found as permanent, although the exception is `ConnectException`: a host name that does not exist stays that way. As a transient error it would cost two unnecessary attempts, and the output line would show "failed after 3 attempts" instead of the real reason, because the worker that sends that final error result does not know why the earlier attempts failed. The cost of this choice: a momentary DNS failure on EC2 becomes an error in the output without another attempt; Amazon's DNS inside the VPC makes this rare.
- Other 4xx as permanent: they describe the request (no permission, gone, bad request), which does not change between attempts. 408 and 429 are the exceptions, because they say "try again later".
- 5xx, timeouts, lost connections and refused connections as transient: these are the examples of transient errors in 0007; the same server may answer a moment later.
- Out-of-memory as transient: it may come from the state of this worker and not from the image; another worker may succeed. If it is caused by the image, the receive count ends it after 3 attempts (0007).
- TLS failures left on neither list: a certificate that has expired cannot be told apart easily from a handshake that failed for a moment. Treating it as transient by mistake costs two attempts, which is the reasoning of 0007 for unknown exceptions.
- Two size limits, in bytes and in pixels: a small compressed file can decode into a huge image, and the memory of Tesseract depends on the number of pixels, not on the size of the file. 25 million pixels at 4 bytes per pixel are about 100 MB of native memory for the decoded image. 10 MB is far more than any image in the sample input file. Both values are guesses until they are measured.
- An empty text as a success: the assignment says that a worker identifies the text in an image "if any" (assignment p. 1), so an image without text is an expected case. OCR worked, and the line in the output shows the image with no text.
- Timeouts of 15 and 30 seconds: tested in the experiment on Windows and on Linux, with every successful download well within them.
- No retry inside the worker: 0007 already defines the retry of a transient error through SQS. A second mechanism would add more to explain and would make the time per message harder to predict.

### Measuring the size limits

- The test server already serves any image a test gives it, with no credential and nothing public in AWS.
- The memory of the worker with the sample's images is measured on EC2, so the measurement on the computer shows how much more an image at a limit takes.

### A rejected response on an HTTP/2 stream

- A `404` is a permanent error whichever protocol carried it (the first list above); the protocol must not change the classification, or every link on an HTTP/2 server that is dead would cost three receives and show `failed after 3 attempts` instead of the real reason.
- The cancel itself is still needed for a response above the limit: an image of 11 MB must not be read to the end to be refused. So the fix is not to remove the cancel but to make the rejection independent of the exception that the cancel causes. It works for all the three paths with one mechanism, and it holds whichever of the two reaches the caller first (an earlier version that only completed the result before the cancel still failed in 1 to 3 of 30 runs).

## Options considered and rejected

- Every `ConnectException` as transient, including a host that does not exist: simpler, but two unnecessary attempts per line, and the reason lost from the output.
- A limit in bytes only: does not protect against a small compressed file that decodes into a huge image.
- An empty text as a permanent error ("no text found"): contradicts "if any" in the assignment; the image was processed correctly.
- Shorter timeouts, for example 5 and 20 seconds: a slow server would be released sooner, but these values were not tested.
- Every 4xx as permanent, including 408 and 429: these two statuses mean that a later attempt may succeed.

### Measuring the size limits

- Public images on the internet near each limit: found by search, and they may disappear.
- A public-read object in a bucket of the test: its public access block must be changed.
- A presigned S3 URL in the image task: a credential in a message.

### A rejected response on an HTTP/2 stream

- Leaving it (a): every dead link on a server with HTTP/2 shows `failed after 3 attempts` and costs three receives.
- The worker's `HttpClient` on HTTP/1.1 only (c): it avoids the cancel's `RST_STREAM`, but gives up HTTP/2 for every server and leaves the race in the code.
- `Stream N cancelled` as a permanent error (d): it hides every real transient case of this error, and a `404` would read `... cancelled` instead of `HTTP 404`.
- Reading and discarding the body of a rejected response instead of cancelling: it works for a `404` (a few hundred bytes), but for `Content-Length` above the limit it reads the whole large body to refuse it.

## Consequences

- The classification is in one place in the worker's code, and every row in the lists above has a test.
- A momentary DNS failure becomes an error in the output.
- The size limits and the timeouts are constants in the code, not settings. Changing them requires a new build.
- The `ec2-deployment` change measures the size limits again, and may change them; on the student's computer, not on the chosen instance type ("Measuring the size limits").

### Measuring the size limits

- The memory of an image at a limit on EC2 is known only by comparison: the memory on the computer at the limit, against the memory on the computer and on EC2 with the sample's images. The README states the limitation.

### A rejected response on an HTTP/2 stream

- The downloader has tests on an HTTP/2 stream (`ImageDownloaderHttp2Test`, with a local server that speaks HTTP/2 over cleartext, built on the Netty classes that the AWS SDK already brings; no new dependency, but a change of the SDK that drops them would break these tests): a `404`, a `Content-Length` above the limit and a body that passes the limit, each 10 times. The tests failed on the code before the fix in 30 of 30 runs, and pass after it. The links of `barcodesoft.com` now end as `HTTP 404`, which the output shows, and cost one receive.
- The same protocol-independent rule holds for any other rejection that the downloader makes in the future: it must be recorded before the body is cancelled.

### The 10 MB limit does not bound the time of the OCR (a known limitation, for the README)

- A file just under the limit of 10 MB, with a lot of detail, is the worst case of the size limits: the image of 10,250,132 bytes of noise took 3.9 minutes of OCR and 730 MB of memory on the student's computer with 24 CPUs (`docs/experiments/ec2-measurement.md`, part 1). On a `t3.small` it produced no result in 12 minutes, so it most probably passed the 5 minutes per message of 0021 and returned to the queue to be received again; this is not proven, because that run left no log (the instance was ended by the test before its log was uploaded, which is why the measurement test now uploads the log every 30 seconds). The image of 25 million pixels, by contrast, took about 10 seconds on a `t3.micro` and 316 to 326 MB.
- So the two limits keep the memory and the file size bounded, but not the time: an image under both limits may still take longer than the limit of 5 minutes per message, and after three such attempts it ends as `failed after 3 attempts` (0007). The limits stay as they are. The README states this as a known limitation.
