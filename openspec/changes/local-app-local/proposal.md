# Proposal

## Why

The local application is the only component that produces the output the user sees, the HTML file. Nothing builds it yet: `LocalApplication.run` only validates its arguments and loads its settings. This is item 3 of `docs/roadmap.md`. It builds the part of the client that runs after the done message: reading the summary file and the texts, and writing the HTML. It does this locally and without AWS, so that `sqs-s3-plumbing` only has to connect the AWS calls to a part that has already been tested on its own.

## What Changes

- In `common`: a record for a summary line, with its own validation and strict JSON reading and writing, used by the manager to write the summary file and by the client to read it (0017). Its fields include the link (0017).
- In `local-app`: reading the summary file, one JSON line per image, sorted by line number (0006). A summary file that cannot be read stops the client with an error that names the line, and no output is written (0018).
- In `local-app`: reading each extracted text through its S3 location, behind a small interface. In this change, a local folder in the test code is the only implementation and stands in for S3 (P1). A missing text becomes an error line with the description `text missing`, and the rest of the output is written (0018).
- In `local-app`: a text that exists but cannot be read, including one whose bytes are not valid UTF-8, becomes an error line with the description `text unreadable`; invalid bytes are reported, never replaced silently (0018).
- In `local-app`: building the HTML in the format of `samples/output-example.html`, in UTF-8, with a doctype and every `<p>` closed (0018). A successful line shows the image and the text; the line breaks at the end of the text are removed, and every other line break becomes `<br>` (0018). A failed line shows the link and the error description, without an image (0018). Every text is escaped (0006).
- In `local-app`: writing the HTML to a temporary file in the folder of `outputFileName` and renaming it; an existing file is overwritten (0019).
- In `local-app`, argument checks at startup, before any call to AWS: the folder of `outputFileName` exists (0019), `outputFileName` is not empty, it is not the same file as `inputFileName` (0019), and it is not an existing folder (0019).
- `LocalApplication.run` does not change. The new classes are called only by tests until `sqs-s3-plumbing` (P1).
- Tests for all of the above, with no AWS and no internet.

## Capabilities

### New Capabilities

- `storage-layout`: the format of the summary file. The roadmap assigns it to this change. Later changes add the bucket, the folders and the `jars` folder.

### Modified Capabilities

- `local-application`: new requirements for reading the summary file and the texts, the HTML, escaping, writing the output file, and the checks of `outputFileName`. The requirement "The input file must exist" changes: it no longer says that the output file is not checked (0019).

## Decisions and open questions

- Implements: 0005 (line numbers, a duplicate link gets two entries), 0006 (the summary file, texts read through their S3 locations, the HTML format, escaping, the line of an image that failed), 0013 (an empty text is a success), and 0017–0019, which record the design answers to Q1–Q13 of this proposal:
  - 0017, the summary line: Q1 (the summary line carries the link) and Q2 (a record of its own for the summary line, in `common`).
  - 0018, building the HTML:
    - Q3: an unusable summary stops the client; a missing text is an error line `text missing`.
    - Q4: UTF-8, a doctype, every `<p>` closed.
    - Q5: each line break of a text becomes `<br>`. Checked against the sample: both of its texts are one line, so there is no contradiction.
    - Q6: the line of an image that failed is the link and the description, without `<img>`.
    - Q11: the line breaks at the end of a text are removed before the others become `<br>`; spaces are kept.
    - Q12: a text that exists but cannot be read is an error line `text unreadable`; invalid UTF-8 is reported, never replaced.
  - 0019, the output file and its arguments:
    - Q7: overwrite, stop on a missing folder, check the folder at startup, temporary file and rename.
    - Q9: reject an empty `outputFileName` and an output that is the input file. An input file with no links is decided in `manager-core`.
    - Q13: an `outputFileName` that is an existing folder is rejected at startup.
  - Q8 and Q10 are decisions about the process of the work, not about the design, so they are recorded in this proposal, as P1 and P2 below.
- Approved by the student: an output with `text missing` lines is a normal run (0018); `\r\n` and `\r` are each one line break (0018); design D1, on condition that the existing `MessageCodec` tests do not change and pass.
- Closes: nothing in `docs/open-questions.md`. Added there: "Blank lines and a final line break in the input file" (manager-core).
- No open question is left in this change.

### P1. In this change, the new code is reached only by tests (Q8)

- Context: this change builds the HTML from a summary file and texts, with no AWS. In the full client this happens after the done message, which needs SQS (`sqs-s3-plumbing`). The assignment's command line has exactly five arguments.
- Decision:
  - `LocalApplication.run` does not change in this change. The classes that read the summary file and the texts, and build and write the HTML, are called only by tests until `sqs-s3-plumbing` calls them after the done message.
  - The text reader that reads from a local folder, in place of S3, is in the test code only.
- Why:
  - The command line stays exactly the assignment's.
  - The same approach as `worker-ocr-local`, where `ImageProcessor` was tested on its own and connected in a later change.
- Options considered and rejected:
  - A tool in the test code, with its own `main`, that builds an HTML from a local folder: can be shown by hand, but it is more code to keep and explain, and it is not part of the product.
  - An extra hidden argument to the JAR: changes the command line of the assignment.
- Consequences: until `sqs-s3-plumbing`, the JAR cannot build an HTML; the end-to-end test of this change shows the whole path instead.

### P2. The new task message moves to `sqs-s3-plumbing` (Q10)

- Context: `docs/roadmap.md` item 3 (`local-app-local`) listed "parsing the input file; creating the new task message". By the architecture, the client does not parse the input file: it uploads it, and the manager splits it into image tasks (0005, 0006). With 0017 the client does not read the input file to build the HTML either. The `NewTask` record already exists in `common` (`project-skeleton`).
- Decision:
  - Creating the new task message moves to `sqs-s3-plumbing` (roadmap item 4), where it is first sent.
  - "Parsing the input file" is removed from this change. The client checks only that the input file exists and can be read (spec `local-application`).
  - `docs/roadmap.md` is updated accordingly.
- Why:
  - A message is created where it is sent; creating it with no queue to send it to would be code with no use.
  - Parsing the input file is the manager's work (0005), and the client does not need it (0017).
- Options considered and rejected: keeping both in this change: code in the client that the architecture does not use.
- Consequences: this change covers only what happens after the done message: the summary file, the texts, the HTML and the output file, and the argument checks of 0019.

## Out of scope

- S3, SQS and EC2: uploading the input file, the response queue, creating and sending the new task message (P2), tags, launching a manager, waiting for the done message, deleting the done message, the response queue and the task folder, and `terminate`. These are `sqs-s3-plumbing` and the changes after it.
- Calling the new classes from `LocalApplication.run`, printing their errors and the exit status (P1, `sqs-s3-plumbing`).
- Writing the summary file. The manager writes it in `manager-core`, with the record of 0017.
- Parsing the input file, and an input file with no links (0019, P2, `manager-core`).
- Retries when reading a text from S3 fails (open question "Retries on network failures", Infrastructure).

## Impact

- `common/src/main/java/dsp/ocr/common/`: the summary line record and its line codec; the strict Jackson configuration shared with `MessageCodec`.
- `local-app/src/main/java/dsp/ocr/localapp/`: new classes for reading the summary file, reading the texts (the interface), escaping, building the HTML and writing the output file. `LocalAppArguments.java` gets the checks of `outputFileName`. `LocalApplication.java` does not change.
- `local-app/src/test/java/dsp/ocr/localapp/`: new tests, and the local folder text reader. `common/src/test/`: tests of the summary line.
- `docs/architecture.md`: the client's shutdown steps, with the new decisions.
- `docs/decisions/0017`–`0019`, `docs/open-questions.md`, `docs/roadmap.md`: already updated with the decisions of this change. `docs/decisions/0003`: its reasoning about the per-manager worker cap now states the accepted limitation with three managers.
- No new dependency: Jackson is already in `common` (0011). No call to AWS.
