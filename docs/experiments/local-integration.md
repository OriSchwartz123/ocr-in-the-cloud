# local-integration: the three components together on one computer

Run on 2026-11-14, from the commit `d5ae484` (the proposal), with the JARs built by `mvnw.cmd clean verify` on the same day. Region `us-east-1`. Real SQS and S3, the credentials of the standard credentials file (`credentials=profile`), no call to EC2. The method is in `openspec/changes/local-integration/` (proposal P1–P6, design D1–D8). The queue URLs, the account number and the bucket name are not recorded here.

## Setup

- One manager: `manager.clients.n=2`, `worker.files.n=12`.
- Two workers, each with 2 processing threads and 2 OCR engines, with the two queue URLs copied from the manager's startup line (P1). The URLs were taken from the log by a command and not typed by hand; the result is the same text.
- Client A: `samples/input-example.txt` (24 links), `manager-clients-n` 2, `worker-files-n` 12.
- Client B: `out/input-b.txt` (the first 5 lines of the sample), the same values, with `terminate`.
- Each component in its own background process, with its log in a file; the clients from two separate launch commands (see "The first attempt").

## Before the run (task 3.1)

Made by a read-only listing in code (design D5 allows "the AWS console, or by code"; no AWS CLI, and no console for the assistant), not in the console.

- Queues with the prefix `dsp-ocr`: none. No message waiting, no queue of an earlier manager.
- The bucket named in `config/app.properties` at first: `ListObjectsV2` gave `AccessDenied` (403). S3 bucket names are global, and the name was probably in use by another account. The student changed `s3.bucket` to a unique name; the listing then answered "the bucket does not exist", which is the normal state before the first client run, and the client created it. For the README (item 12): whoever runs the system, the examiner included, must choose a unique `s3.bucket`.

## The first attempt

I launched both clients from one command, and only client A started. Client A ran alone: its task was received, split into 24 image tasks and finished, with exit status 0 in 23 seconds; the manager never held two tasks, so the run did not test two tasks in parallel (P4, P5). Nothing was left by client B, which never started, and no `terminate` was sent. The output was saved as `out/local-integration-first-run.html`, and the two clients were then run again, from two separate commands, with the manager and the workers kept. The first output and the second are byte-identical.

## The run

| | Start (manager's clock) | Result |
|---|---|---|
| client A | task 6f4d1c63 started 15:34:37.6 | exit 0, 18 s, 24 lines |
| client B | task abadc0b5 started 15:34:48.8 | exit 0, 8 s, 5 lines, `terminate` sent |

- The check of P5 (the manager's log): both tasks were `started` before the `terminate` was received, and before the `terminate` of B was even sent. But the margin before the first `finished` was small: A finished 0.2 seconds after B started (A: `started` 15:34:37.6, B: `started` 15:34:48.8, A: `finished` 15:34:48.9, B: `finished` 15:34:52.2). The two tasks were in the manager at the same time, on two threads (`task-actor-2` and `task-actor-1`), though only for a few seconds, since client A's task was already nearly done when client B started. The two clients were started by two commands, 11 seconds apart, mostly because each client starts the JVM and uploads its input file.
- The `terminate`: logged by the manager as sent at 15:34:53.4, after the launch at 15:31:07; the manager logged "shuts down", waited for its tasks (none were left), deleted its two queues, and logged "has shut down" at 15:34:58.9, 5 seconds later.
- The workers: each logged "the worker stops: the worker queue or the results queue does not exist: the queues of its manager are gone", at 15:34:58.9.
- Exit statuses: the clients' are from the launch script. The manager's and the workers' statuses were not captured, since they ran as background processes; the logs show the paths of the code that return 0 (the manager's shutdown) and 1 (the worker's stop), and no process was left afterwards. A run with the statuses captured is not repeated.

## What the outputs hold

- Client A: 24 `<p>` lines, in the order of the input file; 12 with an image and its text, 12 with an error line (link and a short description). Client B: 5 lines, the first 5 of the input file: 1 with a text, 4 with an error line.
- The error lines: `HTTP 404` (columbiamt.com, idautomation.com), `host not found` (files.microscan.com), and `failed after 3 attempts` (barcodesoft.com: `ocrbrep.png`, `ocramapping.jpg`). Most of the sample's links are from 2009 and are dead; these are correct outputs (0013, 0018).
- Duplicate links each have their own line (0005).
- Every text is HTML-escaped (`&quot;`, `&amp;`, `&lt;`, `&#39;`), and the files are valid UTF-8 (0018).

## Observation, not a failure of the run: `barcodesoft.com`

The two links of barcodesoft.com gave a transient error on every attempt, `ExecutionException: java.io.IOException: Stream N cancelled`, and ended after 3 receives as `failed after 3 attempts` (0007, 0013), in both runs of client A and in client B. "Stream N cancelled" is an HTTP/2 error, with an odd N each time (the client's streams of one connection): the server cancels the stream. Why was not checked, and it is not fixed here. Recorded as a question for the student, with the option of setting the worker's `HttpClient` to HTTP/1.1 (see `docs/open-questions.md`).

## After the run (task 3.6)

Made at 15:36:10, more than 60 seconds after the manager's end, by the same read-only listing.

- Left: `dsp-ocr-input`, with 0 messages visible, not visible and delayed; and the bucket, with 0 objects. Both by design (0022, P2).
- Not left: no `dsp-ocr-worker-*`, `dsp-ocr-results-*` or `dsp-ocr-response-*` queue, and no object under `tasks/`.

## The comparison with `samples/output-example.html`

By the student, in a browser, of `out/local-integration.html` with `samples/output-example.html`: the structure matches the sample: the image and under it the text, line breaks as `<br>`, and an error line with the link and the description only. The OCR is good on the first OCR-A image, with small errors that are expected, and confused on the font-comparison image, which is dense. That is a limit of Tesseract, not a bug of the system.

## What is left in AWS, and the student's answer (task 4.5)

`dsp-ocr-input` and the bucket stay, empty. The student decided not to delete them: the bucket will hold the JARs in `ec2-deployment`, and the client creates the shared input queue whenever it is missing. The cleanup script (item 11) will delete both when it is built. No component and no task deletes them until then.
