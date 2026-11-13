# Design

## Context

- The worker module has only an entry point that loads the six settings from its arguments and returns 0 (`worker/src/main/java/dsp/ocr/worker/Worker.java`). `SettingsLoader.fromArguments` rejects any key that is not one of the six settings.
- The spike `spikes/ocr-comparison/` has a working bytedeco engine (`BytedecoTesseractEngine`: `TessBaseAPI.Init(folder, "eng")` once, then `pixRead`, `SetImage`, `GetUTF8Text`, and explicit release of native memory) and a download with `HttpClient` (connect timeout 15 s, request timeout 30 s, `Redirect.NORMAL`). This design takes both as its starting point, but the spike is not a dependency.
- Decisions implemented here: 0007 (the handling of each type of error, the size check before OCR, catching out-of-memory errors), 0010 (bytedeco, two platforms), 0013 (the lists of errors, the limits, the timeouts, an empty text as a success), 0014 (`ocr.tessdata`, and where the tests look for `eng.traineddata`).
- `tessdata/eng.traineddata` exists at the repository root on the student's computer, and is git-ignored.

The requirements are in the three spec files of this change; this document does not restate them.

## Goals / Non-Goals

**Goals:**

- One method that takes a link and returns an outcome, and never throws. `worker-loop` turns the outcome into an OCR result, a deletion or a release, without knowing anything about HTTP or Tesseract.
- The classification in one class, so that the lists of 0013 can be read and explained in one place, and every row has a test.
- A download that can never hang: every download ends within the timeouts, also when a server stops sending in the middle of the body.
- Tests that need no internet and no AWS.

**Non-Goals:**

- A timeout on the OCR itself. Tesseract has no simple way to stop in the middle; the open question "A worker that is stuck and not dead" stays open.
- Threads that process images in parallel in one worker. The direction (several identical threads, each with its own engine) is in `docs/open-questions.md`; this change only makes sure that the engine allows it (D3).

## Decisions

### D1. Classes in `dsp.ocr.worker`

- `ImageOutcome`: a sealed interface with three records, `Success(String text)`, `PermanentError(String description)` and `TransientError(String reason)`. The reason of a transient error is only for the log; it is never sent (0007).
- `ImageError`: an exception that the download and the OCR engine throw for a condition they detect themselves (an invalid link, a status, a size, not an image, OCR failed). It holds the outcome that the condition leads to, so no code needs to classify it again.
- `ErrorClassifier`: the lists of 0013 as code. `classifyStatus(int)` for an HTTP status, and `classifyException(Throwable)` for every other exception: a cause chain that contains `UnresolvedAddressException` or `UnknownHostException` is a permanent error `host not found`; everything else is a transient error. The one place where the lists live.
- `ImageDownloader`: downloads a link to a temporary file (D2). Safe for several threads; it holds one `HttpClient`.
- `TesseractEngine`: the OCR engine (D3). Implements a small interface, `TextRecognizer` (`String recognize(Path image)`), so that `ImageProcessor` can be tested with a fake engine that returns no text or throws an out-of-memory error. Each instance owns its own `TessBaseAPI`, and the class has no static mutable state, so several instances can exist in one process (D3). One instance is not safe for several threads.
- `ImageProcessor`: `ImageOutcome process(String link)`. Downloads, recognizes, deletes the temporary file in `finally`, and turns every exception and error into an outcome: an `ImageError` gives its own outcome, an `OutOfMemoryError` gives a transient error, and any other `Throwable` goes through `ErrorClassifier`. Logs every error outcome with the link.
- `WorkerArguments`: separates `ocr.tessdata` from the other arguments (D4).

Alternatives:
- Classification spread over the download and the engine, each deciding for its own exceptions: the lists of 0013 would be in several files, and harder to explain and to test.
- An exception hierarchy (`PermanentImageException`, `TransientImageException`) instead of an outcome: `worker-loop` would have to catch and to remember which exception means what; a sealed type with three records makes the compiler check that every case is handled.
- Returning `null` for a transient error: hides the reason, and a forgotten null check becomes a crash.

### D2. The download

- One `HttpClient`, created once, with `connectTimeout` of 15 seconds and `Redirect.NORMAL`, which follows every redirect except one from `https` to `http` (0013).
- The link is checked before any connection: `new URI(link)`, a scheme of `http` or `https`, and a host. Any failure is a permanent error `invalid link`.
- The request is sent with `sendAsync`, and the caller waits with `get(30, SECONDS)` for the response including its whole body. On `TimeoutException`, the future is cancelled, which stops the exchange, and the outcome is a transient error.
  - Why not `send` with the request timeout: the request timeout of `HttpClient` covers the time until the response headers arrive. A server that sends the headers and then stops sending the body would block the worker forever.
  - The total time limit is 30 seconds from the start of the request, as in 0013. The time spent connecting is part of it.
- A body handler of our own, which sees the status and the headers before the body:
  - Status that is not 200: the body is not read; the response is returned with its status, and `ErrorClassifier.classifyStatus` gives the outcome.
  - `Content-Length` above 10 MB: the body is not read; the outcome is a permanent error `image too large: more than 10 MB`.
  - Otherwise, a subscriber that writes the body to the temporary file and counts the bytes. When the count passes 10 MB, it cancels the subscription and fails with the same permanent error. So no more than the limit is read even when `Content-Length` is missing or wrong.
- 10 MB is 10 × 1024 × 1024 bytes.
- The temporary file is created in a folder that is a constructor parameter (default: the system temporary folder), so that a test can check that nothing is left in it.
- The timeouts and the limit are constructor parameters with the values of 0013 as defaults, so that the tests can use a timeout of one second instead of waiting 30.

Alternatives:
- `HttpURLConnection` with a read timeout: the timeout is per read, so a server that sends one byte every few seconds would never time out; and 0013 decided on `HttpClient`.
- Reading the body into memory instead of a file: also bounded by the limit, but Leptonica reads a file by its name, as in the spike, and the file keeps up to 10 MB per image out of the heap.
- Checking `Content-Type`: servers often send a wrong type; Leptonica's check of the content (D3) is the real test.

### D3. The OCR engine

- `TesseractEngine(Path tessdataFolder)`: creates `TessBaseAPI` and calls `Init(folder, "eng")` once. A return value other than 0 throws an exception with the folder; the worker stops at startup (0013, 0014).
- `recognize(Path image)`, in this order:
  1. A file of 0 bytes is a permanent error `not an image`.
  2. `pixReadHeader` reads the width and height from the header of the file, without decoding the image. If it fails, the file is not an image. If width × height (computed as a `long`) is more than 25,000,000, the outcome is a permanent error `image too large: <width>x<height> pixels, limit 25 million` (0013).
  3. `pixRead` decodes the image. `null` is a permanent error `not an image`. Leptonica recognizes the format by the content of the file, not by its name, so the temporary file needs no extension.
  4. `SetImage`, then `GetUTF8Text`. `null` is a permanent error `OCR failed`; an empty string is a success with an empty text (0013).
  5. In `finally`: release the text and the image (`deallocate`, `pixDestroy`), because the garbage collector does not manage native memory. This is the same as in the spike.
- `close()` calls `End()`, and releases only the `TessBaseAPI` of this instance.
- Several instances, no shared state: every native object (`TessBaseAPI`, the image, the text) belongs to one instance or to one call, and the class has no static mutable field. This follows the direction in `docs/open-questions.md` ("How many images in parallel"): several identical threads in a worker, each with its own loop and its own engine. With an engine per thread, no `TessBaseAPI` is shared, so the question whether it is safe for several threads does not arise. No thread is created in this change; the number of threads is set by measurement in `worker-loop`.
- One instance is used by one thread only; this is written in its documentation.

Alternatives: one engine shared by all threads with a lock — only one image would be recognized at a time, so a second thread would help only with downloads; a pool of engines that threads borrow from — more code than an engine per thread, for the same number of engines.

Alternatives:
- Reading the image with `ImageIO` in Java: slower in the spike, and the image would then be in the heap and again in native memory.
- Checking the pixels after `pixRead`: by then the huge image is already decoded in memory, which is what the limit is meant to prevent.

### D4. The `ocr.tessdata` argument (0014)

- `WorkerArguments.parse(String[])` goes over the arguments. Each one that starts with `ocr.tessdata=` is taken out; the rest go, unchanged, to `SettingsLoader.fromArguments`, so the six settings and the rejection of unknown keys work exactly as before.
- The value is checked with its own pattern, letters, digits and `. _ : / - \`, and must be non-empty. Missing, empty, given twice, or with another character (such as a space): a `SettingsException` that names `ocr.tessdata`.
- Nothing changes in `common`: the manager uses `SettingsLoader.fromArguments` directly, which already rejects `ocr.tessdata` as an unknown key.
- `Worker.run`: parses the arguments, checks that `<folder>/eng.traineddata` is a file, creates the `TesseractEngine`, closes it, and returns 0. Any failure prints the error and returns 1. The loop that uses the engine is added in `worker-loop`.
- A Windows path with a space, such as one under `C:\Users\<name with a space>`, is rejected. The repository is at `C:\dev\dsp-ass1`, so this does not affect local runs.

Alternatives: parsing `ocr.tessdata` inside `SettingsLoader` with a flag for the worker: `common` would know about an argument that only one component uses (rejected in 0014).

### D5. Dependencies

- Root `pom.xml`: the properties `bytedeco.version` 1.5.14, `bytedeco.tesseract.version` 5.5.3-1.5.14 and `bytedeco.leptonica.version` 1.87.0-1.5.14, as in the spike, and `dependencyManagement` entries for `tesseract`, `leptonica` and `javacpp`, each without a classifier and with the classifiers `windows-x86_64` and `linux-x86_64`.
- `worker/pom.xml`: `org.bytedeco:tesseract` (the Java classes, which bring `leptonica` and `javacpp` transitively), and the six native artifacts: `tesseract`, `leptonica` and `javacpp`, each for `windows-x86_64` and `linux-x86_64`. Not `tesseract-platform`, which brings every platform (0010).
- The shade configuration does not change; the native libraries are resources inside the JARs and are copied as they are. On the first run on a computer, JavaCPP extracts them to `~/.javacpp/cache` (0010).
- `maven-surefire-plugin` in `worker/pom.xml` gets the system property `tessdata.repo.dir` = `${project.basedir}/../tessdata`, so that the tests find `tessdata/` at the repository root whatever the working directory is (D6).

### D6. Tests

- A local HTTP server from the JDK (`com.sun.net.httpserver.HttpServer`), on `127.0.0.1` and a free port, started once per test class. A handler for each case of the specs: an image, a redirect, 403, 404, 429, 503, an HTML page, an empty body, `Content-Length` of 20 MB, a body of more than 10 MB without `Content-Length`, a server that does not answer, and a body that is closed in the middle.
- Connection refused: a port that was free a moment before and is closed.
- Host not found: the host `host-that-does-not-exist.invalid`. `.invalid` is reserved and never resolves. In addition, `ErrorClassifier` is tested directly with an exception chain built in the test (`ConnectException` with the cause `UnresolvedAddressException`), so that the rule is tested also where the computer's DNS behaves differently.
- The images are drawn in the test with `java.awt` and written as PNG to a temporary folder: `HELLO` in a large font, a white image, and a 6,000 × 5,000 image in one color (small as a file, large in pixels). No image file is added to the repository.
- `eng.traineddata`, in this order: the property `tessdata.repo.dir` (`tessdata/` at the repository root), then the environment variable `TESSDATA_PREFIX`. If neither has the file, the OCR tests call `Assumptions.assumeTrue(false, ...)` with a message that names both places, and JUnit reports them as skipped (0014).
- The tests of the download and of the classification use a fake `TextRecognizer`, so they always run.
- The timeout tests use a timeout of 1 second through the constructor parameter.

Alternatives: a mock HTTP library (WireMock, MockWebServer): another dependency, while the JDK server is enough for these cases; links on the internet: the tests would depend on the network and on sites that change.

### Failure cases

- Broken communication: every way a download can fail is in the lists of 0013, and anything else is a transient error (0007). A download always ends within 30 seconds (D2), so a server that stalls cannot stall the worker.
- A node that stalls inside Tesseract: not handled in this change (Non-Goals). The open question "A worker that is stuck and not dead" covers it.
- A node that dies in the middle (the process is killed, or Tesseract crashes in native code and takes the JVM down): nothing is lost, because nothing is stored and no message is deleted in this change. In `worker-loop`, the message returns to the queue after the visibility timeout, and the receive count ends it after 3 receives (0007).
- An out-of-memory error in Java is caught and becomes a transient error (0013). A native allocation failure inside Tesseract is not a Java error and cannot be caught; it is one of the crashes that the receive count handles. The pixel limit makes both less likely.
- The temporary file is deleted in `finally`, so a failed image does not fill the disk over time.
- A missing or broken `eng.traineddata` is found at startup, once, and not as an error on every image.

### Scalability and threads

- This change starts no thread of its own. `HttpClient` has internal threads: one that manages the connections and a pool that runs the asynchronous work. They are created with the client, once per worker.
- `ImageDownloader` and its `HttpClient` are safe for several threads, so all the threads of a worker can share one.
- `TesseractEngine` is built so that there can be one per thread, with no state shared between instances (D3), and the spec requires that two engines work in one process. Each engine holds its own copy of the language data. In the experiment the whole process with one engine used about 123 MB; the cost of each additional engine is measured in `worker-loop`, together with the 2 vCPUs and the CPU credits of t3 instances, when the number of threads is chosen.
- Memory per image is bounded: at most 10 MB of file on disk, and at most 25 million pixels decoded, about 100 MB of native memory at 4 bytes per pixel, plus what Tesseract allocates while it works. The values will be measured again in `worker-loop` (0013).
- The work of one image does not depend on the size of the task, so more images only mean more image tasks in the queue, which more workers share.

## Risks / Trade-offs

- [`pixReadHeader` may have a different signature in the bytedeco binding than in Leptonica's C API] → the first task checks it against the 1.87.0-1.5.14 JAR before the engine is written. If it is missing, `pixReadHeaderMem` on the file's bytes is the fallback, with the same check.
- [Cancelling the future of `sendAsync` stops the exchange only in JDK 16 and later] → the project runs on Java 17 (0009); a test checks that after a timeout the server sees the connection closed.
- [The cause of `ConnectException` for an unknown host may differ between JDK versions] → the classifier also checks `UnknownHostException`; the experiment saw `ConnectException` on Java 17 and on Java 25; the classifier test does not depend on DNS.
- [A DNS server that answers for names that do not exist, as some home networks do, breaks the `.invalid` test] → the classifier test still covers the rule; the `.invalid` test reports the address it received, so the cause is clear.
- [The limits are guesses (0013)] → they are constructor parameters with defaults, and are measured again in `worker-loop`.
- [The worker JAR grows by about 15 MB (0010)] → expected; it is downloaded from S3 once per instance startup (0009).
- [Leptonica in bytedeco may not read every format on the internet, such as WebP or SVG] → such a file becomes a permanent error `not an image`, which is the right outcome for a format the worker cannot process.

## Migration Plan

Nothing to migrate. `WorkerTest` is updated, because the worker now requires `ocr.tessdata`. To roll back, revert the worker module and the bytedeco entries in the root `pom.xml`.
