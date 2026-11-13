# 0018 — Building the HTML

- Status: accepted

## Context

- The document. The output must be in the format of `samples/output-example.html` (0006). The sample declares `charset=windows-1252`, has no doctype, and leaves its last `<p>` unclosed. Tesseract returns UTF-8 text (0010), which can contain any Unicode character. Raised as Q4 in the `local-app-local` proposal.
- Line breaks in an extracted text. The sample's entry of a successful image is `<img src="LINK"><br>` followed by the text (`samples/output-example.html`). OCR text usually has several lines. HTML joins line breaks in text into spaces. Raised as Q5 in the `local-app-local` proposal.
  - Checked against the sample: both of its texts (`3D Text`, `PEACE`) are one line, so this decision gives exactly the sample's output for them. The tabs and line breaks around the texts in the sample are formatting of the HTML source, which the browser ignores. There is no contradiction.
- Line breaks at the end of a text. By "Line breaks in an extracted text" below, each line break of an extracted text becomes `<br>`. Tesseract usually ends its text with a line break, so almost every entry would end with a `<br>` that `samples/output-example.html` does not have. Raised as Q11 in the `local-app-local` proposal.
- The entry of an image that failed. The assignment says the output line of an image that failed is `<input link> <short exception description>` (assignment p. 1, 0006). The entry of a successful image has an `<img>` with the link (`samples/output-example.html`). Raised as Q6 in the `local-app-local` proposal.
- An unusable summary file, and a missing text. The client reads the summary file and then the text of every successful line (0006). The summary file is written by our own manager, so a summary that cannot be read is a bug or a damaged file. A text is a separate object per line, so one of them can be missing while the rest are there. Raised as Q3 in the `local-app-local` proposal.
- A text that exists but cannot be read. "An unusable summary file, and a missing text" below decides that a missing text becomes an error line with `text missing`. It leaves open a text that exists but cannot be read: its bytes are not valid UTF-8, or the read fails for another reason. The worker always uploads UTF-8 (0010), so invalid UTF-8 means a damaged object or a bug. Raised as Q12 in the `local-app-local` proposal.

## Decision

### The document: UTF-8 and closed paragraphs

- The same structure as the sample: `<html>`, `<head>` with `<title>OCR</title>`, `<body>`, and one `<p>` per line of the summary file.
- In UTF-8: the head declares `<meta charset="utf-8">`, and the file is written in UTF-8.
- `<!DOCTYPE html>` at the start, and every `<p>` is closed.

### Line breaks in an extracted text become `<br>`

- In the entry of a successful image, each line break of the extracted text becomes `<br>`. The text is escaped first (0006), and then the line breaks are replaced.
- A line break is `\n`, `\r\n` or `\r`; each of them becomes one `<br>`.

### Line breaks at the end of a text are removed

- Before the line breaks of a text become `<br>`, the line breaks at its end are removed: any number of `\n`, `\r\n` or `\r` (see "Line breaks in an extracted text" above).
- Only line breaks are removed. Spaces and tabs, at the end or anywhere else, stay as they are.

### The entry of an image that failed: the link and the description only

- The entry of an image that failed is `<p>LINK DESCRIPTION</p>`: the link, one space, and the error description, both escaped (0006). No `<img>`, and the link is text, not a hyperlink.
- The same shape is used for a line whose text is missing, with the description `text missing` (see "An unusable summary file, and a missing text" below).

### An unusable summary file, and a missing text

- A summary file that cannot be read stops the client: it prints an error that names the line of the file and the reason, writes no output file, and exits with a non-zero status. This covers a summary file that does not exist, a line that is not valid JSON or fails validation (0017), and line numbers that repeat or decrease.
- A text that is missing, that is, there is no object at the S3 location of a successful line, does not stop the client. That line is shown as an error line (see "The entry of an image that failed" above), with its link and the error description `text missing`. The rest of the output is written.

### A text that exists but cannot be read

- A text that exists but cannot be read becomes an error line, with its link and the error description `text unreadable`, the same shape as in "The entry of an image that failed" above. The rest of the output is written, and the run is a normal one, as with `text missing` (see "An unusable summary file, and a missing text" above).
- A text is decoded as UTF-8 so that invalid bytes are reported as an error. They are never replaced silently, for example with `�`. Every implementation of reading a text, from a local folder and later from S3, must decode this way, and has a test with invalid bytes.

## Why

### The document

- UTF-8: every character Tesseract returns is shown correctly. With windows-1252, characters outside it would be lost or replaced.
- Closed paragraphs and a doctype: valid HTML, which every browser shows the same way. The sample's unclosed `<p>` is a detail of that file, not part of the format.

### Line breaks in an extracted text

- Keeps the lines of the text, so a text of several lines can be read, and still uses the sample's structure: the sample already separates the image from the text with `<br>`.

### Line breaks at the end of a text

- A one-line text from Tesseract then gives exactly the sample's entry, with no empty line at the end.
- Only line breaks: they are what "Line breaks in an extracted text" turns into markup. Spaces are not turned into anything, and the browser already collapses them, so removing them would change the text for no visible gain.

### The entry of an image that failed

- Exactly the assignment's wording.
- No broken image icon: most failures are links that do not lead to an image (`HTTP 404`, `not an image`).

### An unusable summary file, and a missing text

- A summary that cannot be read gives no reliable list of lines, so any HTML built from it could be wrong while looking right. Stopping makes the bug visible.
- A missing text affects one image only. The user still gets every other line, and the missing one is shown, not hidden.

### A text that exists but cannot be read

- One unreadable object affects one image only, as with a missing text.
- A separate description tells the two cases apart: `text missing` means the object is not there, `text unreadable` means it is there but damaged.
- Reporting and not replacing: a replaced character would hide the damage inside a line that looks successful.

## Options considered and rejected

### The document

- Copying the sample exactly, including windows-1252: identical to the sample, but loses characters.

### Line breaks in an extracted text

- The text as it is: exactly the sample, but a text of several lines is shown as one paragraph.
- The text inside `<pre>`: keeps the lines and the spaces, but with a different font and structure from the sample.

### Line breaks at the end of a text

- Keeping them, so that every line break becomes `<br>` with no exception: one rule, but an extra `<br>` at the end of almost every entry.
- Removing all whitespace at the end (`strip`): also removes spaces and tabs, which are part of the text.

### The entry of an image that failed

- The same shape as a success, with `<img src="LINK"><br>` before the link and the description: one shape for every entry, but a broken image icon for most failures.

### An unusable summary file, and a missing text

- Stopping on a missing text as well: one missing object would lose the whole output.
- Writing the HTML for every summary problem, with an error line for each bad summary line: hides a bug in the manager inside an output that looks normal.

### A text that exists but cannot be read

- Stopping the client, as for an unusable summary file: one damaged object would lose the whole output, which was rejected for a missing text.
- Showing the text with each invalid byte replaced by `�`: hides the damage.

## Consequences

### The document

- The head of the output differs from the sample's; the body has the sample's structure.
- The charset of the file and the `<meta>` declaration must always agree.

### Line breaks in an extracted text

- Line breaks at the end of the text were not covered when this was decided: Tesseract usually ends its text with a line break, which would add a `<br>` after the text that the sample does not have. Raised as Q11 and decided in "Line breaks at the end of a text" above.

### Line breaks at the end of a text

- A text that is only line breaks becomes empty, and its entry is that of an empty text (0013).
- Line breaks at the start or in the middle of a text are not affected.

### The entry of an image that failed

- A failed entry looks different from a successful one, which also makes failures easy to see.

### An unusable summary file, and a missing text

- An output with `text missing` lines is a normal output: the run ends as it does when any other image failed.
- A text that exists but cannot be read (it is not valid UTF-8, or reading it fails) was not covered when this was decided. Raised as Q12 and decided in "A text that exists but cannot be read" above. Retrying a read from S3 that fails stays the open question "Retries on network failures" (Infrastructure).

### A text that exists but cannot be read

- In Java, `new String(bytes, UTF_8)` replaces invalid bytes silently. The S3 implementation in `sqs-s3-plumbing` must decode with a decoder that reports them (`CodingErrorAction.REPORT`), or with a method that already does, such as `Files.readString`.
- A read from S3 that fails for a network reason would also become `text unreadable` unless it is retried; retries are decided in 0020: the SDK's own retry strategy, and a text that still cannot be read becomes `text unreadable`.
