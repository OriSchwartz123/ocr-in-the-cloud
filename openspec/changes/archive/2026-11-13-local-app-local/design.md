# Design

## Context

- `local-app` has `LocalApplication.run`, which parses `LocalAppArguments`, loads `Settings` from `config/app.properties`, logs both and returns 0. `LocalAppArguments.parse` checks, in this order: the count, the fifth argument, the two n values, the input file.
- `common` has `S3Location` (`bucket`, `key`, both non-empty), `OcrResult`, and `MessageCodec`, whose Jackson configuration rejects unknown fields, missing numbers, coercion and trailing tokens (project-skeleton, D5). Jackson is a dependency of every module through `common` (0011).
- `samples/output-example.html`: per image `<p><img src="LINK"><br>TEXT</p>`. Both of its texts are one line.
- The worker extracts text with `GetUTF8Text` (0010), so every text it uploads is UTF-8.
- Decisions implemented here: 0005, 0006, 0013, and 0017–0019, the design answers to Q1–Q13 of the proposal. The answers to Q8 and Q10 are process decisions, P1 and P2 in the proposal. No open question is left in this change.

The requirements are in the two spec files of this change; this document does not restate them.

## Goals / Non-Goals

**Goals:**

- A part that takes a summary file and a way to read texts, and writes the HTML, with no knowledge of SQS or S3. `sqs-s3-plumbing` only supplies an S3 implementation of the text reader, calls this part after the done message, and turns its errors into the exit status (P1).
- Escaping in one function, small enough to explain line by line, with a test for every character it changes.
- Memory that does not grow with the size of the texts: at most one text is in memory at a time.
- Tests with no AWS and no internet.

**Non-Goals:**

- Reading texts in parallel. With a local folder there is nothing to gain; whether parallel GET requests are worth it for S3 is a question for `sqs-s3-plumbing`, after measurement.
- Checking for gaps in the line numbers. The client does not know which line numbers to expect (0017); it checks only that they increase.

## Decisions

These are implementation choices inside the change, each with its alternatives. The behavior they implement is decided in 0017–0019.

### D1. Classes

In `dsp.ocr.common` (0017):

- `SummaryLine`: a record `(int lineNumber, String link, boolean success, S3Location textLocation, String errorDescription)`, with `success(...)` and `error(...)` factory methods and validation in the compact constructor, the same pattern as `OcrResult`. `@JsonInclude(NON_NULL)`, so the field that does not apply is not written.
- `SummaryLineCodec`: `String encode(SummaryLine)` and `SummaryLine decode(String line)`. Every failure is a `MessageFormatException`, as in `MessageCodec`. The manager writes with it in `manager-core`.
- The strict `ObjectMapper` configuration moves from `MessageCodec` to one package-private factory in `common`, used by both codecs, so the two cannot drift apart. `MessageCodec` behaves exactly as before. Approved by the student on one condition: the existing tests of `MessageCodec` are not changed, and they pass.

In `dsp.ocr.localapp`:

- `TextReader`: an interface with one method, `Optional<String> read(S3Location location)`. Empty means there is no object at the location (0018, `text missing`). Any other failure, including bytes that are not valid UTF-8, throws `IOException` (0018, `text unreadable`). The S3 implementation in `sqs-s3-plumbing` maps "no such key" to empty, so the two cases stay apart, and decodes in the same strict way (D5).
- `SummaryReader`: `List<SummaryLine> read(BufferedReader in)`. Reads and validates the whole summary (D3, D4). Every problem throws `SummaryException` with the line of the file and the reason. It takes a reader, not a path, because in `sqs-s3-plumbing` the summary comes from S3.
- `Html`: `escape(String)` (D2) and `lineBreaks(String)`, which first removes the line breaks at the end of the text (0018), then turns each other `\r\n`, `\r` and `\n` into `<br>` (0018). It is applied to a text that is already escaped; escaping does not touch line breaks, so the order does not change the result.
- `HtmlReport`: `write(List<SummaryLine> lines, TextReader texts, Writer out)`. Writes the head, one entry per line, and the end of the document (D6). An empty `Optional` from `TextReader` gives an error entry `text missing`, and an `IOException` gives `text unreadable`; the exception is logged with the line number and the location, and writing goes on (0018).
- `OutputFile`: `write(Path output, Content content)`, with the temporary file and the rename (D7). `Content` is a small interface of its own with one method, `writeTo(Writer)`, that may throw `IOException`; `Consumer<Writer>` was rejected because it cannot throw a checked exception, and writing to a `Writer` throws `IOException`, so every call would have to be wrapped in an unchecked exception and unwrapped again. Knows nothing about HTML.
- `HtmlOutput`: the one method `sqs-s3-plumbing` calls: `build(BufferedReader summary, TextReader texts, Path output)`. Reads the summary with `SummaryReader`, and only then writes with `OutputFile` and `HtmlReport`. It is the only class that knows the order of D3.

In the test code of `local-app` (P1):

- `LocalFolderTextReader`: reads `<root>/<bucket>/<key>` (D5).

Alternatives:
- One class that does everything: harder to test, since every test would need files on disk.
- Building the HTML as a `String`: a task of thousands of images would hold every text in memory at once. A `Writer` lets a test pass a `StringWriter` and still keeps memory bounded.
- `TextReader` that throws `NoSuchFileException` for a missing text: works, but S3 has its own exception for this, and every implementation would have to translate into a file-system exception. `Optional` says "missing" without an exception, and is the normal case of 0018, not an error.
- Escaping and line breaks in one function: line breaks are only for the text, not for the link or the description, so they are kept apart.

### D2. Escaping

- One function for element content and attribute values: `&` → `&amp;` (first, so that the entities added after it are not escaped again), `<` → `&lt;`, `>` → `&gt;`, `"` → `&quot;`, `'` → `&#39;`.
- Every attribute value is written in double quotes, so `"` is enough for attributes; `'` is escaped too, so that the function is safe even if an attribute is later written in single quotes.
- Applied to every inserted text, with no exceptions: the extracted text, the link (in `src` and in the error entry), and the error description. The fixed parts of the document are the only text not escaped.
- `<br>` for line breaks is added after escaping (0018), so it is the only markup inside a text, and it comes from our code, not from the text.
- Written by hand, in a few lines.

Alternatives:
- Apache Commons Text (`StringEscapeUtils.escapeHtml4`) or the OWASP Java Encoder: a new dependency, which by 0011 would need its own decision, for five replacements.
- Escaping only `<` and `&`: enough inside an element, but a `"` in a link would end the `src` attribute and let the rest of the link add attributes.
- Escaping every character outside ASCII as `&#…;`: not needed in a UTF-8 file (0018), and it makes the HTML unreadable.

### D3. Order of work: the summary first, then the texts

- `SummaryReader` reads and validates the whole summary before the output file is opened. A summary line is small (a line number, a link, a location or a short description, about 200 bytes), so even a large task fits in memory; the texts, which can be large, are not part of it.
- Then `HtmlReport` streams: for each line, it reads one text, escapes it, writes it, and drops it.
- So an unusable summary is found before anything is written, and no output file is created (0018). A text that is missing does not stop the writing (0018). A failure in the middle, such as a disk error, is handled by the temporary file (D7).

Alternatives: streaming the summary too, line by line — memory would be constant, but an invalid summary line could be found after half of the HTML is written; reading all texts first and then writing — every text in memory at once.

### D4. Reading the summary file

- Read as UTF-8, line by line. One empty line at the end (after the final line break) is ignored; any other empty line is an invalid line.
- Each line is decoded by `SummaryLineCodec`, with the strict rules of D1.
- The line numbers are checked in one pass: each must be greater than the one before. A repeat or a decrease is an error that names both line numbers.
- The error of `SummaryException` is `summary file line <n>: <reason>`, where `<n>` is the line of the file, from 1.

Alternatives: Jackson's `MappingIterator` over the whole file — reads JSON values, not lines, so two objects on one line, or one object over two lines, would pass, and the format is one object per line (`storage-layout`).

### D5. Reading a text from a local folder

- `LocalFolderTextReader` resolves `<root>/<bucket>/<key>`, normalizes it, and refuses a path outside `<root>` (a key with `..`).
- A path that does not exist gives `Optional.empty()`.
- It reads with `Files.readString(path, UTF_8)`, which throws `MalformedInputException`, an `IOException`, on bytes that are not valid UTF-8, and never replaces them (0018).
- The S3 implementation must keep this property. `new String(bytes, UTF_8)` replaces invalid bytes with `�` silently, so it is not allowed; the bytes are decoded with `UTF_8.newDecoder()`, which reports by default (`CodingErrorAction.REPORT`). A test with invalid bytes is required for every implementation (0018).

Alternatives: replacing invalid bytes and showing the rest of the text — rejected in 0018, since it hides the damage.

### D6. The HTML

The exact output, with `\n` as the line separator on every platform, so that a test can compare strings:

```
<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>OCR</title></head><body>
<p><img src="LINK"><br>TEXT</p>
<p>LINK DESCRIPTION</p>
</body></html>
```

- The first `<p>` is a successful line (0018): `LINK` escaped; `TEXT` escaped, its final line breaks removed, and its other line breaks turned into `<br>`. An empty text, or one of line breaks only, gives `<p><img src="LINK"><br></p>`.
- The second `<p>` is a failed line, or a line whose text is missing or unreadable, whose `DESCRIPTION` is `text missing` or `text unreadable` (0018). The link and the description are both escaped, with one space between them.
- The charset of the `Writer` and the `<meta>` declaration come from one constant, so they cannot disagree (0018).

Alternatives: the platform line separator — the HTML would differ between Windows and Linux, and the tests would need two expected strings; browsers do not care either way.

### D7. Writing the output file (0019)

- `OutputFile.write(Path output, Content content)`, where `Content` is its own interface with `writeTo(Writer)` that may throw `IOException`, and not `Consumer<Writer>`, which cannot throw a checked exception (see D1):
  1. The folder is `output.toAbsolutePath().getParent()`. If it is not an existing folder, an `IOException` that names it.
  2. `Files.createTempFile(folder, "ocr-", ".tmp")`, in the same folder, so the rename stays on the same disk.
  3. Writes through a `BufferedWriter` in UTF-8, and closes it.
  4. `Files.move(temp, output, REPLACE_EXISTING, ATOMIC_MOVE)`. On the same disk the rename is one step, so a reader sees either the old file or the new one, never half of it.
  5. On any failure, the temporary file is deleted in `finally`, and an existing output file is left as it was.
- `LocalAppArguments.parse`, after the input file check, in this order: `outputFileName` is not empty (0019); its folder exists (0019); it is not an existing folder (`Files.isDirectory`, 0019); and, only when the output exists, `Files.isSameFile(input, output)` is false (0019). The file system decides whether two names are the same file, so `./input.txt` and a different letter case on Windows are both caught. The folder check comes before the same-file check, so a folder is never compared with the input file.

Alternatives:
- `Files.write` straight to the output: a crash leaves a half-written file, which 0019 rejects.
- The temporary file in the system temporary folder: may be on another disk, and then the move is a copy and not one step.
- Comparing the two names as strings: misses `./input.txt`, a different letter case, and links.

### D8. Tests

- `common`: `SummaryLine` and `SummaryLineCodec`: the two exact JSON lines of the `storage-layout` spec; a round trip; every invalid case of the spec. `MessageCodec`'s existing tests pass unchanged after the shared configuration (D1).
- `Html`: one test per escaped character; a text with none of them unchanged; `&lt;` becomes `&amp;lt;`; `\n`, `\r\n` and `\r` each become one `<br>`; line breaks at the end are removed and a space before them is kept; a text of line breaks only becomes empty.
- `LocalFolderTextReader`: a file with the byte `0xFF` throws `IOException`, and no text with `�` is returned (0018).
- `SummaryReader`: a valid file; one empty line at the end; an empty line in the middle; a repeat and a decrease; an invalid line, named by its line in the file.
- `HtmlReport` with a `StringWriter`: the exact HTML of D6 for a summary of four lines, one success whose text ends with a line break, one failure, one missing text and one unreadable text. This one test shows 0018 together.
- The other scenarios of the `local-application` spec, each its own test.
- A counting fake `TextReader`: each text is read exactly once, in line order, and the text of line 2 only after the entry of line 1 has been written.
- `OutputFile` in `@TempDir`: written and read back; an existing file replaced; a missing folder named; a failure in the middle leaves no output and no temporary file, and an existing output unchanged.
- `LocalAppArgumentsTest`: the four new checks, and that each fails before the settings are loaded.
- End to end: the 24 links of `samples/input-example.txt` in a summary, every fourth a failure and one missing text, texts in `@TempDir`, `HtmlOutput.build` to a file; read back, 24 entries in order.

### Failure cases

- Node dies: if the client process is killed while writing, only the temporary file is left, and `outputFileName` is either absent or the old file (D7). In the full client, the done message is deleted only after the HTML is built (0007), so a client that dies here leaves the done message in its queue; whether a client can resume is the open question "A client that crashed midway — can it resume?" (Local application). A temporary file left by a killed process is not deleted by anyone; its name starts with `ocr-` and ends with `.tmp`, so it is easy to recognize.
- Node stalls: reading a local file does not stall. Reading from S3 can, and its timeouts belong to `sqs-s3-plumbing`.
- Broken communication: none in this change. A text that is missing is an error line `text missing` (0018); a text that cannot be read is an error line `text unreadable` (0018). With S3, a read that fails for a network reason would also become `text unreadable` unless it is retried; retries are the open question "Retries on network failures" (Infrastructure).
- A damaged text (invalid UTF-8): reported as `text unreadable`, never shown with replaced characters (0018).
- A broken summary file (a bug in the manager): found before anything is written (D3), reported with its line (D4), and no output is written (0018).
- A mistake in the output path: found at startup, before any AWS work (0019).

### Errors leaving `HtmlOutput.build`

Everything below leaves `build` and is for the caller (`sqs-s3-plumbing`, P1) to turn into a message and an exit status. In every case no output file is created, an existing `outputFileName` is unchanged, and no `ocr-*.tmp` file is left, except where a point says otherwise. The exceptions were checked against the code, not only the spec.

- `SummaryException` (unchecked), from `SummaryReader`. The message is `summary file line <n>: <reason>`, and the reason is one of: `the line is empty`; the message of `SummaryLineCodec` (`summary line is not valid JSON: …`, `invalid summary line: …`, or a field message such as `lineNumber must be at least 1, but was 0`); `line number <a> is not greater than the line number <b> before it`. For a codec failure the cause is the `MessageFormatException`. It means the summary is broken, which is a bug in the manager and not a user error (D3, D4, 0018). Found before the temporary file is created. In the spec and the design.
- `IOException` while reading the summary (`readLine`). The message is the JDK's, for example `MalformedInputException: Input length = 1` if the caller built a strict UTF-8 reader and the bytes are invalid, or a network error if the summary comes from S3. It means the summary could not be read. Found before the temporary file is created. Not in the spec: the spec covers a summary file that does not exist, which `build` cannot see because it receives an open reader (a follow-up of `sqs-s3-plumbing`).
- `IOException` `the folder of the output file does not exist: <folder>`, from `OutputFile`. The folder was checked at startup and has disappeared since (D7, 0019). In the spec. When the output path is a file system root, `<folder>` is `null`.
- `IOException` from the file system, with the JDK's message, when creating the temporary file, opening it, writing, closing, or renaming (disk full, no permission, a read-only folder, and on Windows an output file that is open in another program). It means the HTML could not be written. Covered by the scenario "A failure in the middle" in general terms; the individual causes are not listed.
- `IOException` `the file system cannot rename the output file in one step: <output>`, with the `AtomicMoveNotSupportedException` as the cause (D7, Risks). In the design.
- `IOException` `MalformedInputException: Input length = 1` from the UTF-8 encoder, when a link or an error description contains an unpaired surrogate (a JSON escape such as `\ud800`). A text cannot cause it, since texts are decoded strictly. Not in the spec or the design. Checked with a probe; the build ends with this exception and leaves nothing behind.
- Any `RuntimeException` thrown by `TextReader`, for example an SDK exception from the S3 implementation. `HtmlReport` catches only `IOException`, so it is not turned into `text unreadable`: it stops the whole build and leaves `build` unchanged. The temporary file is deleted. Not in the spec; D1 says that every other failure throws `IOException`, which is a rule for the implementer, and the follow-up of `sqs-s3-plumbing` is to enforce it with a test.
- `NullPointerException` (`line is null`) when a summary line is the JSON value `null`. `SummaryLineCodec.decode` returns `null` for it instead of rejecting it, and `SummaryReader` does not check. Checked with a probe. Not in the spec or the design, and it is a defect: the spec says that an invalid line is `SummaryException` with its line number. Found before the temporary file is created.
- An `IOException` thrown while deleting the temporary file, in the `finally` of `OutputFile.write`, replaces the exception that was already being thrown, and the original is lost. Rare (on Windows, a locked file). Not in the spec or the design. In this case the temporary file may be left.
- Programming errors are not handled: a null argument gives `NullPointerException`, and `OutOfMemoryError` for a very large summary is an `Error`. Not in the spec.

What the caller does: `SummaryException` says that the summary is unusable; every other exception says that the HTML could not be built. In both cases the client does not write an output, prints the message and exits with a non-zero status; what else it does with the done message, the response queue and the task folder is an open decision of `sqs-s3-plumbing` (see its follow-up).

Caught inside, never leaving `build`:
- `IOException` from `TextReader.read` for a successful line: logged as a warning with the line number, the location and the exception, and shown as the entry `text unreadable` (0018). The build goes on.
- An empty `Optional` from `TextReader.read` is not an exception: shown as `text missing` (0018).
- `MessageFormatException` from the codec: turned into `SummaryException` with the line of the file (D4).
- `AtomicMoveNotSupportedException`: turned into the `IOException` above.

### Scalability and threads

- One thread. The client has nothing else to do while it builds the HTML.
- Memory: the summary lines (small, D3) plus one text at a time. The size of the texts does not affect memory.
- Time: one read per image, in order. For a local folder this is fast. For S3 it is one GET per image (0006, Consequences), and parallel reads are left to `sqs-s3-plumbing`, after measurement.
- Several clients on one computer: each has its own output file, its own temporary file (a unique name from `createTempFile`) and its own task folder, and the code has no shared state, so they do not affect each other. Two clients with the same `outputFileName` would both succeed, and the last rename wins; that is the user's choice of names.

## Risks / Trade-offs

- [Moving the Jackson configuration out of `MessageCodec` could change its behavior] → the configuration is moved, not changed, and every existing `MessageCodec` test must pass unchanged (D8).
- [`ATOMIC_MOVE` is not supported on some file systems] → it is supported on NTFS and on ext4, the two file systems the client runs on; if it is not supported, `Files.move` throws, the temporary file is deleted, and the error is reported, so nothing is half written.
- [A link with the scheme `javascript:` in `src`] → browsers do not run scripts from an image source, and escaping prevents any new element or attribute. The worker already rejected anything that is not `http` or `https` as `invalid link` (0013), and such a line is a failed entry, which has no `<img>` (0018).
- [An extracted text with no line breaks and a very large size] → still one text in memory, bounded by what the worker could extract from a 25-million-pixel image (0013).

## Migration Plan

Nothing to migrate: no part of the client builds HTML today. To roll back, remove the new classes and their tests, revert the four checks in `LocalAppArguments`, and move the Jackson configuration back into `MessageCodec`.
