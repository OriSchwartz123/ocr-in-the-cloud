# Tasks

All tasks run locally; none needs an AWS account or the internet (assignment p. 5). In every fix group the test comes first, is run on the current code and seen to fail for the stated reason, and only then is the code changed (P1).

## 1. The JSON value `null` in `MessageCodec`

- [x] 1.1 Add a new test class in `common` for `MessageCodec` (design D5): the bodies `null` and ` null ` with `decode`, `decode(body, Done.class)` and `decodeOneOf`. Each must throw `MessageFormatException`. Also in this class: the bodies `[]`, `123`, `"x"` and `true` with the same three methods, each a `MessageFormatException`. Verify before the fix: the `null` tests fail, `decode` returns `null` and the other two throw `NullPointerException`; the four non-object tests already pass, since they only guard behavior that is already correct (if one fails, fix it in this task and record it); record this in the task. Result before the fix: 8 of 24 failed, exactly the `null` and ` null ` cases: `decode` returned nothing, and `decode(body, Done.class)` and `decodeOneOf` threw `NullPointerException`; the 16 non-object cases passed. The `SummaryLineCodec` cases are in the same class (`JsonValueBodyTest`): its `null` cases failed the same way.
- [x] 1.2 Make `MessageCodec.decode(String)` throw `MessageFormatException` when the result is `null` (design D1). Verify: the test of 1.1 passes, every existing test in `common` passes, and `git diff` shows no change to an existing test file. Result after the fix: all 24 pass, and every existing test passes.

## 2. The JSON value `null` in `SummaryLineCodec`

- [x] 2.1 Add tests (design D5): in a new test class in `common`, `SummaryLineCodec.decode` of `null` and ` null ` throws `MessageFormatException`, and so do `[]`, `123`, `"x"` and `true` (these four already pass before the fix; if one fails, fix it in this task and record it); in `SummaryReaderTest`, a file whose line 2 is `null` throws `SummaryException` whose message starts with `summary file line 2`; in `HtmlOutputTest`, the same file leaves no output file and no temporary file. Verify before the fix: the codec test fails because `decode` returns `null`, and the other two fail with `NullPointerException`; record this in the task. Result before the fix: the `null` codec cases failed (see 1.1); `SummaryReaderTest` (line 2 is `null`) and `HtmlOutputTest` (null line, existing output kept) each failed with `NullPointerException`; the non-object tests passed. The `SummaryLineCodec` test class is `JsonValueBodyTest`, shared with 1.1.
- [x] 2.2 Make `SummaryLineCodec.decode` throw `MessageFormatException` when the result is `null` (design D1). Verify: the tests of 2.1 pass, and all existing tests in `common` and `local-app` pass. Result after the fix: the tests of 2.1 pass, and the whole build passes (`clean verify`).

## 3. A link or description that cannot be written as UTF-8

- [x] 3.1 Add tests (design D5): in `SummaryReaderTest`, a link with `\ud800` and an error description with `\ud800` each throw `SummaryException` that names the line and the field (`link`, `error description`); a lone `\udc00` is rejected; a link with a valid pair (`😀`) is accepted. In `HtmlOutputTest`, a summary with such a link on line 2 leaves no output file and no temporary file, and an existing output unchanged. Verify before the fix: the rejection tests fail (`SummaryReader` accepts the line, and `build` throws `MalformedInputException` after the temporary file was created); the valid-pair test already passes, which is expected; record this in the task. Result before the fix: the five rejection tests failed (3 in `SummaryReaderTest`: `SummaryReader` accepted the line; 2 in `HtmlOutputTest`: `build` threw `MalformedInputException` and not `SummaryException`); the valid-pair test passed, as expected.
- [x] 3.2 Add the check to `SummaryReader` (design D2): after decoding a line, before comparing line numbers. Verify: the tests of 3.1 pass, and all existing tests pass, including the end-to-end test with the 24 sample links. Result after the fix: all pass, including the end-to-end test with the 24 sample links (`clean verify`).

## 4. The deletion failure of the temporary file

- [x] 4.1 Add the seam: the package-private `TempFileDeleter` and the overload of `OutputFile.write` that takes it, with the public method calling it with `Files::deleteIfExists` (design D4). No change of behavior. Verify: every existing test of `OutputFile` and `HtmlOutput` passes without change. Result: the seam is added, the public `write` calls it with `Files::deleteIfExists`, and every existing test passes without change.
- [x] 4.2 Add the tests to `OutputFileTest` (design D5): a content that throws `IOException("original")` with a deleter that throws `IOException("cannot delete")` gives an exception whose message is `original` and whose suppressed exception is `cannot delete`; the same with a `RuntimeException` as the original; after a successful write the deleter is not called; after a failure a working deleter is called once with the temporary file. Verify before the fix: the first two fail because the exception is `cannot delete` and has no suppressed exception; the others pass; record this in the task. Result before the fix: three failed: the `IOException` case (the exception was `cannot delete`), the `RuntimeException` case (the exception was the `IOException` from the deletion), and "the deleter is not called after a successful write" (the old `finally` also called it after a successful rename, where it deletes nothing). One more than this task predicted; the last one is a real difference of the new code and is intended. The working-deleter test passed.
- [x] 4.3 Change `OutputFile.write` to catch, delete, add the suppressed exception and rethrow (design D3). Verify: the tests of 4.2 pass, and all existing tests pass. Result after the fix: all pass.

## 5. Integration check before commit

- [x] 5.1 Run `mvnw.cmd clean verify`. Verify: the build succeeds and all tests pass in every module. Result: `clean verify` passes in every module.
- [x] 5.2 Run `git status`. Verify: no output file, temporary file or build output appears as a new file, and no existing test file in `common` was changed. Result: only the intended files changed, and `git diff` shows no change under `common/src/test/` (the one test file there is new).
- [x] 5.3 Scan the changed files for AWS access key IDs (`AKIA`, `ASIA`), secret access keys and session tokens. Verify: nothing is found; if anything is found, stop and do not commit. Result: nothing found.

## Workflow follow-up

- `manager-core`: the open question on validating the summary line and the OCR result on creation (`docs/open-questions.md`).
- Summarize what was implemented and why, in terms the student can explain in the exam, with references to 0012 and 0017–0019 (CLAUDE.md).
- Archive the change after the student has reviewed it.
