# Proposal

## Why

Checking the exceptions that can leave `HtmlOutput.build` and the message decoding (the archived `local-app-local` design, section "Errors leaving `HtmlOutput.build`", and a probe of `MessageCodec`) found three defects that break rules the specs and decisions already state. Each one lets a bad input end in the wrong kind of failure: a `NullPointerException` where a `SummaryException` or a message format error is required, a failure after work has begun where a summary should be refused up front, and a lost original error. None of them is a new feature.

## What Changes

- A summary line that is the JSON value `null` is rejected by `SummaryLineCodec.decode` with a `MessageFormatException`, so `SummaryReader` throws `SummaryException` with the line of the file, as the `storage-layout` and `local-application` specs already require. Today `decode` returns `null` and `SummaryReader` fails with `NullPointerException`.
- A message body that is the JSON value `null` is rejected by `MessageCodec.decode` with a `MessageFormatException`. Today `decode(body)` returns `null`, and `decode(body, Type.class)` and `decodeOneOf` fail with `NullPointerException`; a consumer that catches only `MessageFormatException` would not log and delete such a message, which 0012 requires. Found by checking the same defect in the second codec.
- A summary line whose link or error description cannot be written as UTF-8 (an unpaired surrogate, such as the JSON escape `\ud800`) is rejected when the summary is read, as a `SummaryException` that names the line, before any output is written. Today the build fails later with a `MalformedInputException` from the writer, after the temporary file was created.
- When writing the output file fails and deleting the temporary file fails too, the original exception is thrown and the deletion failure is attached to it with `addSuppressed`. Today the deletion failure replaces the original.
- Tests that a body or line that is a JSON value but not an object is rejected: an array (`[]`), a number (`123`), a string (`"x"`) and `true`, in both codecs. Checked with a probe: all of them are already rejected with `MessageFormatException`, so these are tests only, and they pass before and after.
- For each fix, a test that fails before the fix and passes after it (P1). The tests of the previous bullet are the exception: they cannot fail, since there is no defect.
- No change to `LocalApplication`, the argument checks, the HTML, or any other behavior.

## Capabilities

### New Capabilities

None.

### Modified Capabilities

- `local-application`: "An unusable summary file stops the client" covers a line that is the JSON value `null`, and a link or error description that cannot be written as UTF-8. "The HTML is written to the output file" says that a failure to delete the temporary file does not hide the original error.
- `storage-layout`: "An invalid summary line is rejected" also rejects the JSON value `null`.
- `message-protocol`: "Invalid message bodies fail with a clear error" also covers a body that is the JSON value `null`.

## Decisions and open questions

- Implements and conforms to: 0012 (a body that cannot be decoded is logged and deleted; here a `null` body is made to count as one), 0017 (the summary line is validated and decoded with the same strict rules), 0018 (an unusable summary stops the client and writes nothing; bytes are never replaced), 0019 (the output file through a temporary file). No decision is changed.
- No existing decision has to change. The rejection of an unwritable link or description is made in the client's reading of the summary, not in the record, so the validation list of 0017 is unchanged.
- Added to `docs/open-questions.md` (section manager-core): whether the summary line and the OCR result should reject such a string on creation, so that the manager can never write it. Not decided here.
- Closes: nothing in `docs/open-questions.md`.

### P1. Each fix starts with a test that fails (the student's requirement)

- Context: the defects were found by reading and probing the code, and no existing test covers them.
- Decision: for each defect, first write the test and run it on the current code to see it fail for the stated reason (`NullPointerException`, a returned `null`, a wrong exception type, a lost original exception); only then change the code and run the test again. The task of each fix records both results.
- Why: a test that has never failed has not shown that it tests the defect.
- Options considered and rejected: writing the fix and the test together, and checking by reasoning that the test would have failed.
- Consequences: for the temporary file, a test needs a way to make the deletion fail, which cannot be done portably with files; design D4 adds a small seam for it, as a first task with no change of behavior.

## Out of scope

- Everything else in the error map of `HtmlOutput.build` and `LocalAppArguments.parse`: the `InvalidPathException` for the input path (an open question), a `RuntimeException` from `TextReader` (a follow-up of `sqs-s3-plumbing`), a summary file that does not exist, the other `IOException` cases, null arguments and `Error`s.
- Validation on creation in `SummaryLine` and `OcrResult` (open question above).
- What the client does when building the HTML fails (open question, sqs-s3-plumbing).
- The archived `local-app-local` change is not edited: its list of errors describes the code at that time.

## Impact

- `common/src/main/java/dsp/ocr/common/`: `MessageCodec` and `SummaryLineCodec`, one check each. `common/src/test/`: new test classes only; the existing test files do not change.
- `local-app/src/main/java/dsp/ocr/localapp/`: `SummaryReader` (the UTF-8 check) and `OutputFile` (the suppressed exception, and the seam). `local-app/src/test/`: new tests in `SummaryReaderTest`, `HtmlOutputTest` and `OutputFileTest`.
- `openspec/specs/`: the three capabilities above, at archive.
- No new dependency, no AWS call.
