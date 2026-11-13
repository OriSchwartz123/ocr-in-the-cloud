# 0017 — The summary line: its link and its record

- Status: accepted

## Context

- The link. The HTML shows the link of every line: as the image source of a successful line, and as text in the line of an image that failed (0006, `samples/output-example.html`). 0006 lists the fields of a summary line as the S3 location of the text or the error description, without the link. The OCR result already carries the link (0005). Raised as Q1 in the `local-app-local` proposal.
- The record. The manager writes the summary file and the client reads it (0006). Its lines could reuse the OCR result message as `MessageCodec` encodes it, or have a type of their own. Raised as Q2 in the `local-app-local` proposal.

## Decision

### The link

- Every summary line carries the link of its line, in addition to the fields listed in 0006. The manager copies it from the OCR result.
- The client builds the HTML from the summary file and the texts only. It does not read its input file again.

### The record

- A summary line is a record of its own in the shared module (`common`), used by the manager to write the file and by the client to read it.
- Its fields: line number (`lineNumber`), link (`link`, see "The link" above), success or error (`success`), and the S3 location of the text (`textLocation`: `{bucket, key}`, only on success) or the error description (`errorDescription`, only on error). The field that does not apply is not written. There is no `type` and no `taskId`.
- It is validated on creation, the same way as the OCR result: a line number of at least 1, a non-empty link, and exactly one of the location and the description. It is decoded with the same strict JSON rules as messages: an unknown field, a missing number or a wrong type is rejected.

## Why

### The link

- The line numbers are set only by the manager, when it splits the input file into image tasks (0005). If the client numbered the lines of its input file too, the two would have to agree on every detail (blank lines, a final line break, CRLF), and a mismatch would show a text next to the wrong image without any error.
- The client does not need the input file after it has uploaded it.

### The record

- A summary line is a format of a file in S3, not a message. It is not sent on a queue, so it needs no message type, and the task ID is already known from the folder and from the done message.
- One class in the shared module means the manager and the client cannot disagree on the format, the same reason the message classes are shared (0005).

## Options considered and rejected

### The link

- The client reads its own input file and maps a line number to a link: the summary file stays exactly as 0006 lists it, but the numbering of lines would be implemented twice, in two components.

### The record

- Each line is the OCR result exactly as `MessageCodec` encodes it: no new class, but `type` and `taskId` repeat on every line, and the file format would change whenever the message changes.

## Consequences

### The link

- Extends the list of fields of a summary line in 0006; nothing else in 0006 changes.
- The client cannot check for a gap in the line numbers, since it does not know which line numbers to expect; it checks only that they are in increasing order (0018).
- The summary file is slightly larger: one link per line.

### The record

- One more record in `common`, close to `OcrResult`.
- The field names are written in the `storage-layout` spec, which owns the format of the summary file.
