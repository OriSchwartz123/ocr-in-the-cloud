# Proposal

## Why

The worker is the only component that does OCR, and nothing in the product does it yet: the worker entry point only loads its settings. This is item 2 of `docs/roadmap.md`. It builds the processing of a single image from a link, locally and without AWS, so that the worker loop (item 5) can be added on top of a part that has already been tested on its own.

## What Changes

- In `worker`: downloading an image from a link with the Java `HttpClient`, with the timeouts and the size limits of 0013.
- In `worker`: OCR of the downloaded image with Tesseract 5.5.3 through bytedeco (0010). One engine is created once and reused for every image.
- In `worker`: error classification. The processing of one image ends in exactly one of three outcomes: a success with the extracted text (possibly empty), a permanent error with a short error description, or a transient error. The lists of errors of each type are those of 0013; an exception on neither list is a transient error (0007). Out-of-memory errors are caught as well (0007).
- In `worker`: a new required argument, `ocr.tessdata=<folder>`, the folder of `eng.traineddata` (0014). It is not one of the six shared settings. At startup, the worker checks it and initializes the OCR engine, and exits with a non-zero status if either fails.
- In `worker/pom.xml` only: the bytedeco dependencies, with native libraries for `windows-x86_64` and `linux-x86_64` only (0009, 0010).
- Tests that run without the internet: a local HTTP server from the JDK serves every case of the classification. The tests that need `eng.traineddata` look in `tessdata/` at the repository root, then in `TESSDATA_PREFIX`, and are skipped with a message if the file is in neither (0014).

## Capabilities

### New Capabilities

- `worker`: processing an image task. In this change: downloading an image from a link, OCR, error classification, and the worker's `ocr.tessdata` argument. Later changes add uploading the text, sending the OCR result, and the loop over the worker queue.

### Modified Capabilities

- `system-settings`: the worker accepts one argument that is not a shared setting, `ocr.tessdata`, with its own validation that also allows `\`.
- `build-and-packaging`: the OCR dependencies are only in `worker`, with native libraries for two platforms; a clean build without `eng.traineddata` still succeeds.

## Decisions and open questions

- Implements: 0007 (the handling of each type of error, the default for an exception on neither list, the size check before OCR, catching out-of-memory errors), 0010 (the OCR library), 0013 (the lists of errors, the size limits, the timeouts, an empty text as a success), 0014 (the `ocr.tessdata` argument and where the tests look for `eng.traineddata`).
- Closes: "Error classification — the exact list of permanent errors and transient errors" (Worker). It is recorded in 0013 and has been removed from `docs/open-questions.md`.
- Stays open:
  - The source and the version of `eng.traineddata` in the cloud (Worker), for `ec2-deployment`.
  - How many images in parallel (Worker), for `worker-loop`. The direction is recorded there: several identical threads, each with its own loop and its own OCR engine, with the number set by measurement. This change builds the engine so that several instances can exist with no shared state, without creating threads. With an engine per thread, the question whether one `TessBaseAPI` is safe for several threads does not arise.
  - The final visibility timeout (Parameters), for `worker-loop`. That change also measures the size limits again (0013).

## Out of scope

- SQS and S3: receiving image tasks, the receive count, extending and releasing the visibility timeout, uploading the text, sending OCR results. These are `sqs-s3-plumbing` and `worker-loop`. In this change, an outcome is returned to the caller; nothing acts on it yet.
- Threads in the worker, and watching the manager's heartbeat.
- The worker's user-data command and the value of `ocr.tessdata` in the cloud (`ec2-deployment`).
- A command-line mode that runs OCR on one link.
- Retries inside the worker (0013).

## Impact

- `worker/pom.xml`: the bytedeco dependencies (`tesseract`, `leptonica`, `javacpp`), with two platform classifiers each. `worker.jar` grows by about 15 MB (0010).
- `pom.xml` (root): the bytedeco versions in `dependencyManagement`, so that they are set in one place.
- `worker/src/main/java/dsp/ocr/worker/`: new classes for the arguments, the download, the OCR engine, the classification and the outcome; `Worker.java` checks `ocr.tessdata` and initializes the engine at startup.
- `worker/src/test/java/dsp/ocr/worker/`: new tests; `WorkerTest` is updated for the new required argument.
- `docs/decisions/0013`, `docs/decisions/0014`, `docs/open-questions.md`: already updated with the decisions of this change.
- No change in `common`, `local-app` or `manager`, and no call to AWS.
