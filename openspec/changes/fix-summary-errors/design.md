# Design

## Context

- `SummaryLineCodec.decode` and `MessageCodec.decode` call `mapper.readValue(...)`. For the JSON value `null`, Jackson returns `null` and does not throw. Checked with a probe: `SummaryLineCodec.decode("null")` returns `null`, and `SummaryReader` then fails with `NullPointerException` on `line.lineNumber()`; `MessageCodec.decode("null")` returns `null`, and `decode(body, Done.class)` and `decodeOneOf` fail with `NullPointerException` on `message.getClass()`.
- `HtmlReport` writes through the writer of `OutputFile`, which uses `Files.newBufferedWriter` with the UTF-8 charset of `Html.CHARSET`. That writer reports a string it cannot encode (an unpaired surrogate) as a `MalformedInputException`, after the temporary file was created. Checked with a probe. Jackson accepts the JSON escape `\ud800` in a string.
- `OutputFile.write` deletes the temporary file in a `finally`. An `IOException` from that deletion replaces the exception that was already being thrown.
- Decisions: 0012, 0017, 0018, 0019. The requirements are in the three spec files of this change; this document does not restate them.

## Goals / Non-Goals

**Goals:**

- The three defects fixed in the smallest code that can be explained line by line.
- A test for each that is seen to fail before the fix (P1).

**Non-Goals:**

- Validating the summary line or the OCR result on creation (open question, manager-core).
- Any other exception of the error map.

## Decisions

### D1. `null` in `MessageCodec` and `SummaryLineCodec`

- In each codec, after `readValue`, a result of `null` throws `MessageFormatException`: `invalid message: the body is the JSON value null` in `MessageCodec.decode(String)`, and `invalid summary line: the line is the JSON value null` in `SummaryLineCodec.decode`.
- In `MessageCodec` the check is in `decode(String)`, which `decode(String, Class)` and `decodeOneOf` both call, so one check covers all three.
- Jackson only returns `null` for the literal `null` token (with spaces around it too); a body that is not JSON is reported by Jackson as before, so no other behavior changes.
- The check is written in both codecs separately, three lines each. The messages differ, and `StrictJson` would need a helper that takes the message, for no gain.

Alternatives:
- Handling `null` in `SummaryReader` and in each consumer: every caller would have to remember it; a codec that returns `null` for a valid-looking input is the defect.
- A Jackson setting: there is no setting that makes a `null` root value fail (`FAIL_ON_NULL_CREATOR_PROPERTIES` and `FAIL_ON_NULL_FOR_PRIMITIVES` are about properties, not the root).
- Checking only in `decodeOneOf` and `decode(String, Class)`: leaves `decode(String)` returning `null`.

### D2. A link or description that cannot be written as UTF-8

- In `SummaryReader`, after a line is decoded and before the line numbers are compared, the link, and the error description when there is one, are tested with `Html.CHARSET.newEncoder().canEncode(text)`. A failure is a `SummaryException`: `summary file line <n>: the link cannot be written as UTF-8 (an unpaired surrogate)`, and the same with `the error description`.
- `canEncode` is the same test that the writer applies when it writes, so a string it accepts is a string the writer can write, and a valid pair such as `😀` is accepted. The charset is the constant that the output file and the `<meta>` declaration already use (0018), so the check and the writer cannot disagree.
- A new encoder is made for each check, because an encoder is not thread-safe and the check is a few microseconds.
- Not checked: the text (decoded strictly from UTF-8, so it has no unpaired surrogate), and the bucket and the key (never written to the HTML).
- The check is in the reading of the summary, so it happens before the temporary file exists, which is the category of a broken summary (0018, D3 of `local-app-local`).

Alternatives:
- In the constructor of `SummaryLine`: also stops the manager from writing it, but adds a validation to the list of 0017 and, for symmetry, to `OcrResult` (0005); it is an open question and not decided here.
- A loop with `Character.isSurrogate` and pairing: more code than `canEncode` and a second definition of "valid".
- Replacing the character with `?` or `�`: rejected in 0018 for bytes, for the same reason: it hides the damage.
- Leaving it to the writer: the build fails with `MalformedInputException` after the temporary file was created, and the message does not name the line.

### D3. The suppressed exception in `OutputFile.write`

- The `try/finally` becomes `try/catch`: on any `Throwable` while writing or renaming, the temporary file is deleted, a failure of that deletion is added to the original with `addSuppressed`, and the original is rethrown. After a successful rename there is nothing to delete, so the success path has no deletion.
- The behavior is the same for every case except the one that was wrong: a deletion failure no longer replaces the error.

Alternatives:
- Keeping `finally` and testing inside it whether an exception is in flight: Java does not tell a `finally` block that, so it needs a flag variable, which is more code than the `catch`.
- `try-with-resources` with a custom `AutoCloseable` that deletes the file: it does the suppression by itself, but it is a new class, for six lines.

### D4. A seam for testing the deletion failure

- A deletion that fails cannot be made to happen with real files in a way that works on both Windows and Linux: on Linux it needs a read-only folder, which Windows does not honor, and on Windows an open handle does not reliably block deletion from Java.
- `OutputFile` gets a package-private interface `TempFileDeleter` with one method, `void delete(Path temp) throws IOException`, and a package-private overload `write(Path output, Content content, TempFileDeleter deleter)`. The existing `write(Path, Content)` calls it with `Files::deleteIfExists`.
- The first task adds the seam and changes no behavior; the existing tests of `OutputFile` pass unchanged. Then the failing test is written (P1).

Alternatives:
- A mocking library: a new dependency (0011), for one test.
- Making the field non-final and replacing it by reflection: more fragile than a parameter.
- No test for this fix: against P1.

### D5. Tests

- `common`, in new files, with the existing test files unchanged: `MessageCodec` with `null` and ` null ` for `decode`, `decode(body, Done.class)` and `decodeOneOf`, each a `MessageFormatException`; `SummaryLineCodec` with `null` and ` null `.
- `SummaryReaderTest`, added tests: a file whose line 2 is `null` gives `SummaryException` that starts with `summary file line 2`; a link with `\ud800` and an error description with `\ud800` each give `SummaryException` with the line, naming the field; a link with a valid pair (`😀`) is accepted; a lone low surrogate `\udc00` is rejected too.
- `HtmlOutputTest`, added tests: a summary with an unwritable link on line 2 leaves no output and no temporary file, and an existing output unchanged.
- `OutputFileTest`, added tests: a content that throws `IOException("original")` and a deleter that throws `IOException("cannot delete")` give an exception with the message `original` and a suppressed exception `cannot delete`; the same with a `RuntimeException` as the original; a deleter is not called after a successful write; a deleter that works is called once with the temporary file after a failure.
- Each test is run before its fix and the failure is recorded in the task (P1).

### Failure cases

- Node dies, node stalls, broken communication: not applicable to the three fixes; they are about the content of a summary line, a message body, and the order of cleanup. For a process that is killed while writing, nothing changes: only the temporary file is left (D7 of `local-app-local`).
- A deletion that fails with the original error present: the temporary file stays in the folder, as before, and now the log of the caller can show both errors.

### Scalability and threads

- No change. The new check is linear in the length of the link and the description, once per line; the codecs and the reader have no shared state.

## Risks / Trade-offs

- [`canEncode` rejects something the writer would accept, or the reverse] → both use the same charset and the same encoder rules; the tests include a valid pair, a lone high surrogate and a lone low surrogate, and the end-to-end test of `local-app-local` (24 links) still passes.
- [A `null` message body was meant to be handled by a consumer as something else] → no consumer exists yet (`sqs-s3-plumbing`), and 0012 says every body that fails to decode is logged and deleted.
- [The seam widens `OutputFile` for one test] → it is package-private, and the public method is unchanged.

## Migration Plan

Nothing to migrate. To roll back, revert the commits of this change; no data or message format changes.
