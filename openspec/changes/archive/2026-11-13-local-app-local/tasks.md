# Tasks

All tasks run locally; none needs an AWS account or the internet (assignment p. 5).
## 1. Remaining decisions

- [x] 1.1 Record the student's answers to Q11, Q12 and Q13 in 0018 (Q11, Q12) and 0019 (Q13), and fold them into this change with `/opsx:update`. Verify: `openspec validate local-app-local --strict` passes, and no open question is left in proposal.md or design.md.

## 2. The summary line, in `common`

- [x] 2.1 Move the strict `ObjectMapper` configuration of `MessageCodec` to a package-private factory in `common`, unchanged (design D1). Verify: `git diff` shows no change under `common/src/test/`, and every existing test in `common`, including all `MessageCodec` tests, passes. This is the student's condition for D1; if any existing test would have to change, stop and ask.
- [x] 2.2 Add `SummaryLine` and `SummaryLineCodec` (design D1, 0017). Verify with unit tests: the two exact JSON lines of the `storage-layout` spec are encoded, and decode back to equal records; both a location and a description, neither, the field `text`, a missing `lineNumber`, a `lineNumber` of 0, an empty link, and text that is not JSON are each rejected with a `MessageFormatException` whose message names the problem.

## 3. Reading the summary file

- [x] 3.1 Add `SummaryReader` and `SummaryException` (design D1, D3, D4, 0018). Verify with unit tests: a file of three lines is read into three lines in order; one empty line at the end is ignored; an empty line in the middle, an invalid line 2, a repeated line number and a decreasing line number each throw `SummaryException` with `summary file line <n>` and the reason, and the order error names both line numbers.

## 4. Reading the texts

- [x] 4.1 Add the `TextReader` interface in main code, and `LocalFolderTextReader` in test code (design D1, D5, P1). Verify with unit tests: a text at `<root>/<bucket>/<key>` is returned exactly, including line breaks and non-ASCII characters; a missing file gives an empty `Optional`; a file that contains the byte `0xFF` throws `IOException`, and no text containing `�` is returned (0018); a key with `..` that leads outside the root is refused.

## 5. Escaping and line breaks

- [x] 5.1 Add `Html.escape` (design D2). Verify with unit tests: each of `& < > " '` becomes its entity; a text with none of them is returned unchanged; `&lt;` becomes `&amp;lt;`; an empty text stays empty.
- [x] 5.2 Add `Html.lineBreaks` (design D1, 0018). Verify with unit tests: `a\nb`, `a\r\nb` and `a\rb` each become `a<br>b`; `a\n\nb` becomes `a<br><br>b`; `a\n`, `a\r\n` and `a\r\n\r\n` become `a`; `a \n` becomes `a ` (the space is kept); `\n\n` becomes empty; `\na` becomes `<br>a` (only the end is trimmed).

## 6. Building the HTML

- [x] 6.1 Add `HtmlReport.write` (design D1, D6, 0018). Verify with a unit test against a `StringWriter`: the exact HTML of design D6 for a summary of four lines: one success whose text ends with `\n`, one failure, one missing text and one unreadable text.
- [x] 6.2 Add tests for the other scenarios of the `local-application` spec: the doctype, the meta and the closed `<p>`; `שלום` and `€` unchanged; three lines in order; the same link on two lines with their own texts; an empty text gives `<p><img src="LINK"><br></p>`; a failed line is `<p>LINK HTTP 404</p>` with no `<img>`; the text of line 2 missing gives `<p>LINK text missing</p>` and lines 1 and 3 are written; a missing text on line 1 and invalid UTF-8 on line 2 give `text missing` and `text unreadable`; `3D Text\r\n\r\n` gives no `<br>` after the text; a text of `\n\n` gives the entry of an empty text; `<b>a & "b"</b>` as text, `http://example.com/a.png?x="><script>` as a link, and `<` and `&` in a description are escaped, and the HTML has no `<b` or `<script` element. Verify: all pass.
- [x] 6.3 Add a test with a counting fake `TextReader` (design D8). Verify: each text is read exactly once, in line order, and the text of line 2 is read only after the entry of line 1 has been written.
- [x] 6.4 Add the handling of an `IOException` from `TextReader` (design D1, 0018). Verify with unit tests: a fake that throws for line 2 gives `<p>LINK text unreadable</p>` for line 2, lines 1 and 3 are written, and the log has the line number and the location; with `LocalFolderTextReader` and a text file that contains `0xFF`, the output has `text unreadable` and no `�`. The log line (line number and location) is not tested: the behavior is already tested, and the log is only for debugging.

## 7. Writing the output file

- [x] 7.1 Add `OutputFile.write` (design D7, 0019). Verify with unit tests in `@TempDir`: the file is written in UTF-8 and read back equal; an existing file is replaced; a missing folder throws an `IOException` that names it; when the content fails in the middle, `outputFileName` does not exist (or an existing one is unchanged), and no `ocr-*.tmp` file is left.
- [x] 7.2 Add `HtmlOutput.build` (design D1, D3). Verify with unit tests: an invalid summary throws `SummaryException`, and no output and no temporary file exist afterwards, also when the output already existed before.

## 8. The output file argument

- [x] 8.1 Add the checks of `outputFileName` to `LocalAppArguments.parse`, after the input file check (design D7, 0019). Verify with unit tests in `LocalAppArgumentsTest` and `LocalApplicationTest`: `missing-folder/out.html` fails with an error that names `missing-folder`; `out.html` with no folder is accepted; `""` fails with an error that names outputFileName; `./input.txt` for `input.txt` fails with an error that names both; an existing folder (`samples`) as the output fails with an error that names it, and the folder is unchanged; each fails before the settings are loaded (no settings file in the test), and the usage line is printed. The existing tests still pass.

## 9. Integration check before commit

- [x] 9.1 Add the end-to-end test (design D8): the 24 links of `samples/input-example.txt` in a summary, every fourth one a failure, one missing text and one text with invalid UTF-8, texts in `@TempDir`, `HtmlOutput.build` to a file. Verify: the file has 24 entries in line order, with the failed, missing and unreadable ones as error entries; open it once in a browser and check that it looks as expected. Opened once in a browser by the student: the structure is right (success, failure, `text missing`, `text unreadable`); the images in success lines are broken because the test invents the links and texts, which is expected.
- [x] 9.2 Run `mvnw.cmd clean verify`. Verify: the build succeeds and all tests pass in every module.
- [x] 9.3 Run `java -jar local-app/target/local-app.jar samples/input-example.txt out.html 2 5` from the repository root, then with `missing-folder/out.html`. Verify: the first logs the arguments and the settings and exits 0, unchanged (P1); the second exits 1 with an error that names `missing-folder`. No AWS call is made.
- [x] 9.4 Update the "Local application" section of `docs/architecture.md`: startup step 1 checks the output file argument (0019); shutdown step 3 reads and checks the summary before anything is written, shows a missing text as `text missing`, and writes through a temporary file (0018, 0019); the HTML format (0018); and part 2, step 25, the same. Verify: the text matches the decisions and the specs of this change.
- [x] 9.5 Run `git status`. Verify: no output file, temporary file or build output appears as a new file.
- [x] 9.6 Scan the changed files for AWS access key IDs (`AKIA`, `ASIA`), secret access keys and session tokens. Verify: nothing is found; if anything is found, stop and do not commit.

## Workflow follow-up

- `sqs-s3-plumbing`: an S3 implementation of `TextReader` that maps "no such key" to an empty `Optional`, decodes with a reporting UTF-8 decoder and not `new String(bytes, UTF_8)`, and has its own test with invalid bytes (0018); calling `HtmlOutput.build` from `LocalApplication.run` after the done message and before it is deleted (0007); printing `SummaryException` and other errors and returning a non-zero status; creating and sending the new task message (P2).
  - Opening the summary file, and handling a summary file that does not exist as 0018 requires (the error and no output), because `HtmlOutput.build` receives an already open reader.
  - The S3 `TextReader` wraps every failure, including SDK exceptions, in an `IOException`, so that it becomes `text unreadable` and does not stop the whole build; `HtmlReport` catches only `IOException`. With a test that proves it: a fake S3 client that throws an SDK exception (not an `IOException`) gives `text unreadable` for that line, and the other lines are written.
  - Open decision, not decided: what the client does when building the HTML fails (see "Errors leaving `HtmlOutput.build`" in design.md). 0007 says the done message is deleted only after the HTML is built, so after a failure it stays in the queue. Not decided: whether the response queue and the task folder are deleted, which exit status is used, and whether a `SummaryException` is treated differently from an `IOException`. Related: the open question "A client that crashed midway — can it resume?".
- `manager-core`: writing the summary file with `SummaryLineCodec`, and the open question on blank lines and an input file with no links (0019).
- Summarize what was implemented and why, in terms the student can explain in the exam, with references to 0005, 0006, 0013 and 0017–0019 (CLAUDE.md).
- Archive the change after the student has reviewed it.
