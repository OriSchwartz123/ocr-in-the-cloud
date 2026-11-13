# Tasks

All tasks run locally; none needs an AWS account or the internet (assignment p. 5). The OCR tests need `eng.traineddata` in `tessdata/` at the repository root, which exists on the student's computer.

## 1. Dependencies

- [x] 1.1 Add the bytedeco version properties and the `dependencyManagement` entries to the root `pom.xml`, and the seven bytedeco dependencies to `worker/pom.xml` (design D5). Verify: `mvnw.cmd verify` succeeds; `mvnw.cmd dependency:tree` shows `org.bytedeco` artifacts in `worker` only, and none in `common`, `local-app` or `manager`.
- [x] 1.2 Check the signature of `pixReadHeader` in the `leptonica` 1.87.0-1.5.14 JAR (`javap` on `org.bytedeco.leptonica.global.leptonica`), and record the overload that will be used in a comment in the engine task (design D3, Risks). If it is missing, use `pixReadHeaderMem` as the design says. Verify: the chosen method is named in the code of task 4.2.
- [x] 1.3 List the contents of `worker/target/worker.jar`. Verify: native libraries exist under `windows-x86_64` and `linux-x86_64` and under no other platform (spec `build-and-packaging`, "OCR dependencies only in the worker").

## 2. Outcome and classification

- [x] 2.1 Add `ImageOutcome` (sealed, with `Success`, `PermanentError`, `TransientError`) and `ImageError` (design D1). Verify with unit tests: each record rejects a null value; a permanent error rejects a description longer than 200 characters or with a line break (spec `worker`, "The error description is short").
- [x] 2.2 Add `ErrorClassifier.classifyStatus` (design D1, 0013). Verify with a parameterized unit test: 408, 429, 500, 502, 503 and 504 are transient; 204, 301, 400, 401, 403, 404 and 410 are permanent with the description `HTTP <status>`.
- [x] 2.3 Add `ErrorClassifier.classifyException` (design D1, 0013). Verify with unit tests on exception chains built in the test: `ConnectException` with the cause `UnresolvedAddressException`, and an `UnknownHostException` wrapped in an `ExecutionException`, are permanent `host not found`; a plain `ConnectException`, `HttpConnectTimeoutException`, `HttpTimeoutException`, `IOException("Connection reset")`, `EOFException`, `SSLHandshakeException` and `IllegalStateException` are transient.
- [x] 2.4 Add a reference to 0013 in the worker section of `docs/architecture.md`, in the main loop steps about permanent and transient errors. Verify: the steps still match 0007, and name 0013 for the lists.

## 3. The download

- [x] 3.1 Add a test helper that starts the JDK `HttpServer` on `127.0.0.1` and a free port, with one handler per case of design D6. Verify: a test that requests the image path gets status 200 and the expected bytes.
- [x] 3.2 Add `ImageDownloader` with the link check, `sendAsync` with the total deadline, and the body handler with the byte limit (design D2). The timeouts, the limit and the temporary folder are constructor parameters, with the values of 0013 as defaults. Verify with unit tests against the local server: `ftp://example.com/a.png` and `http://exa mple.com/a.png` give `invalid link` without a connection; 404 gives `HTTP 404`; 403 gives `HTTP 403`; 503 and 429 are transient; a 301 to the image downloads the image; `Content-Length` of 20 MB gives `image too large` and the server sees that the body was not read; a body of more than 10 MB without `Content-Length` gives `image too large`; a body closed in the middle is transient.
- [x] 3.3 Add the timeout and connection tests (spec `worker`, "Transient errors": refused connection and timeout; "Permanent errors": unknown host). Verify with unit tests: with a 1-second total timeout, a server that sends nothing ends in a transient error within 3 seconds, and the server sees the connection closed; a port with nothing listening is transient; `http://host-that-does-not-exist.invalid/a.png` gives `host not found`.

## 4. The OCR engine

- [x] 4.1 Add the test helper that finds `eng.traineddata`: first `tessdata.repo.dir`, then `TESSDATA_PREFIX`, and otherwise skips the test with a message that names both places (design D6, 0014). Add the system property to `maven-surefire-plugin` in `worker/pom.xml` (design D5). Verify: with `tessdata/` at the root, a test that uses the helper runs; with `-Dtessdata.repo.dir=missing` and no `TESSDATA_PREFIX`, it is reported as skipped with the message.
- [x] 4.2 Add `TextRecognizer` and `TesseractEngine` (design D3), and the test helper that draws PNG images with `java.awt`. Verify with unit tests that use the real engine: `HELLO` is recognized; a white image is a success with an empty or whitespace text; a 6,000 × 5,000 PNG gives `image too large` without decoding; an HTML file and a 0-byte file give `not an image`; two images in a row are recognized with one engine, and `Init` was called once; two engines in the same process each recognize an image, and after the first is closed the second still recognizes one (spec `worker`, "OCR engines are independent"); the class has no static mutable field; a folder without `eng.traineddata` makes the constructor fail with a message that names the folder.

## 5. Processing an image

- [x] 5.1 Add `ImageProcessor.process(String link)` (design D1): download, recognize, delete the temporary file in `finally`, and turn every `ImageError`, `OutOfMemoryError` and other `Throwable` into an outcome; log every error outcome with the link. Verify with unit tests that use a fake `TextRecognizer`: a recognizer that throws `OCR failed` gives a permanent error `OCR failed`; one that throws `OutOfMemoryError` gives a transient error, and the next call with a working fake succeeds; one that throws `IllegalStateException` gives a transient error; `process` never throws.
- [x] 5.2 Add the end-to-end test with the real engine and the local server (spec `worker`, "Processing an image ends in exactly one outcome", "No downloaded file is left behind"). Verify: the `HELLO` image is a success that contains `HELLO`; an HTML page with status 200 is `not an image`; after both, the temporary folder given to the downloader is empty.

## 6. The `ocr.tessdata` argument and the entry point

- [x] 6.1 Add `WorkerArguments.parse` (design D4, 0014). Verify with unit tests for every scenario of the `system-settings` delta: `ocr.tessdata=C:/dev/dsp-ass1/tessdata` and `ocr.tessdata=C:\dev\dsp-ass1\tessdata` are accepted with the six settings; a value with a space, an empty value, a missing argument and a second `ocr.tessdata` fail with a settings error that names `ocr.tessdata`; an unknown key other than `ocr.tessdata` is still rejected by name.
- [x] 6.2 Add tests that the manager and the local application reject `ocr.tessdata`. Verify: `Manager.run` with the six settings and `ocr.tessdata=/opt/tessdata` returns 1 with an error that names `ocr.tessdata`; `SettingsLoader.fromFile` with a file that contains `ocr.tessdata` fails with an unknown-key error.
- [x] 6.3 Update `Worker.run` (design D4): parse the arguments, check `eng.traineddata`, create and close the engine, return 0, or print the error and return 1. Update `WorkerTest`. Verify with unit tests: without `ocr.tessdata`, status 1 and an error that names `ocr.tessdata`; with an empty folder, status 1 and an error that names `eng.traineddata` and the folder; with valid settings and `tessdata/` at the root, status 0 (skipped, with the message, if the file is not found).
- [x] 6.4 Run the JAR by hand from the repository root: `java -jar worker/target/worker.jar` with the six settings and `ocr.tessdata=C:\dev\dsp-ass1\tessdata`. Verify: it logs the settings and the folder, and exits 0; with no arguments it exits 1 with a settings error. Tesseract is not installed on the computer (spec `build-and-packaging`, "The worker JAR runs OCR without installing anything").
- [x] 6.5 Document the worker's arguments in the worker section of `docs/architecture.md` (startup: `ocr.tessdata`, 0014) and in the "Shared module" section, which says that `ocr.tessdata` is not one of the shared settings. Verify: the text matches 0014 and the `system-settings` delta.

## 7. Integration check before commit

- [x] 7.1 Run `mvnw.cmd clean verify` with `eng.traineddata` in `tessdata/`. Verify: the build succeeds, all tests pass, and none is skipped.
- [x] 7.2 Run `mvnw.cmd clean verify -Dtessdata.repo.dir=missing` with `TESSDATA_PREFIX` unset. Verify: the build succeeds, the OCR tests are reported as skipped with the message, and the download and classification tests pass (spec `build-and-packaging`, "Clean clone without the language data").
- [x] 7.3 Run `git status` after the build. Verify: neither `tessdata/` nor any build output or temporary image appears as a new file.
- [x] 7.4 Scan the repository for AWS access key IDs (`AKIA`, `ASIA`), secret access keys and session tokens, including the changed `pom.xml` files and the new tests. Verify: nothing is found; if anything is found, stop and do not commit.

## Workflow follow-up

- `ec2-deployment` must put `ocr.tessdata=<folder>` in the worker's user-data command, with a Linux path (0014), and close the open question about the source and the version of `eng.traineddata`.
- `worker-loop` measures the size limits again (0013), and sets the number of threads, each with its own engine, by measurement (direction in `docs/open-questions.md`).
- Summarize what was implemented and why, in terms the student can explain in the exam, with references to 0007, 0010, 0013 and 0014 (CLAUDE.md).
- Archive the change after the student has reviewed it.
