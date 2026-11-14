# 0023 — The lines of the input file

- Status: accepted

## Context

The manager splits the input file into image tasks, one per line, and identifies an image by its line number (0005). Only the manager numbers lines (0017). The assignment does not say what a blank line is, and `samples/input-example.txt` has 24 links, then an empty 25th line, then a final line break. 0019 left an input file with no links to this change. 0018 requires that invalid bytes are never replaced silently. Raised as Q2 and Q3 in the `manager-core` proposal.

### Blank lines and the line numbers

- A naive split of the sample gives an empty 25th line. A file written on Windows ends its lines with `\r\n`. Q2.1 and Q2.2.

### An input file with no links

- An empty file, or a file of blank lines, gives a task with no image tasks. Q2.3.

### Decoding

- Bytes that are not valid UTF-8 can reach a link, and from it the summary file. The client already rejects a summary line that cannot be written as UTF-8 (`fix-summary-errors`). Q3.

## Decision

### Blank lines and the line numbers

- The bytes are split at each line break. The line number of a link is its line in the file, counted from 1, so the numbers can have gaps.
- A `\r` before a line break is removed. The text after the last line break, when it is empty, is not a line.
- A line that is empty, or has only spaces and tabs, is blank: it gets no image task and no summary line.
- The spaces and tabs at both ends of a link are removed. Nothing inside a link is changed; a link that is not valid is the worker's permanent error (0013).
- The rule is one function in the shared module, used by the manager and by the client, so the two cannot disagree.

### An input file with no links

- The client rejects it at startup, with the checks of its arguments and before any call to AWS, with an error that names the file. It uses the function of the shared module.
- The manager still handles a task with no lines: an empty summary file and a done message at once.

### Decoding

- Each line is decoded as UTF-8 with a decoder that reports invalid bytes, after the split; the byte of a line break never appears inside a UTF-8 character of more than one byte.
- A line with invalid bytes gets no image task. The manager records an error for it itself, with the description `the line is not valid UTF-8`, and the link written with each invalid byte as `\xNN`.
- A UTF-8 byte order mark at the start of the file is removed.
- `SummaryLine` and `OcrResult` do not change: a strict decoder never produces an unpaired surrogate, and the input file is the only source of a link.

## Why

### Blank lines and the line numbers

- The numbers in the log match the line in an editor. The client already accepts gaps, since it checks only that the numbers increase (0017, 0018).
- A file from Notepad and a file from Linux give the same lines.
- One function: the reason of 0017 for not numbering lines twice, applied to the one rule that both components need.

### An input file with no links

- The client: the mistake is found before any work on AWS, the reason of 0019 for its other checks.
- The manager: it does not rely on a check in another component, so it never gets stuck on such a task.

### Decoding

- Nothing is replaced silently (0018), the other lines of the file are processed as usual, and the user sees which line was broken.
- No change to the records: 0005 and 0017 stay as they are.

## Options considered and rejected

### Blank lines and the line numbers

- Only links are counted, 1 to k: after a blank line in the middle, every number differs from the line in the editor.
- A blank line gets an error line: the sample file would get an error entry for its empty 25th line.
- Only an empty line is blank, and nothing is cut: a line of spaces becomes an image task that fails.
- The rule written separately in the client and in the manager: two copies that can disagree.

### An input file with no links

- Only the manager handles it: the user finds out after a whole run on AWS.
- Only the client rejects it: a manager that gets such a task anyway would depend on the client being right.

### Decoding

- Strict decoding of the whole file, and no processing of a file with an invalid byte: the protocol cannot tell the client that its task failed, so it would wait forever.
- Lenient decoding, with `�`: against 0018, and the worker would report a misleading error.
- The records reject a string that cannot be written as UTF-8: adds a validation to 0005 and 0017, in every component.

## Consequences

### Blank lines and the line numbers

- The line numbers of a task are not always 1 to k.
- The `manager` module and the `local-app` module use the same function from the shared module.

### An input file with no links

- One more check in the client, and one more requirement in the `local-application` spec. It closes the item that 0019 left open.

### Decoding

- One more path in the manager: an error result that no worker sent.
- The client's check of a summary line that cannot be written as UTF-8 stays as the last line of defense.
