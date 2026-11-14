# 0006 — Data in S3

- Status: accepted

## Context

According to the assignment, the texts are uploaded to S3 (assignment p. 1), the manager produces a summary file and the client produces HTML (assignment p. 4). An SQS message has a size limit. The assignment recommends a dedicated bucket (assignment p. 7).

### The key of the input file

- The decision above puts the input file in the folder `tasks/<task ID>/`, without naming its object. The client chooses the key, and puts it in the new task message. Raised as Q9 in the `sqs-s3-plumbing` proposal.

### The key of a text object

- The decision above puts the texts in `tasks/<task ID>/texts/`, one file per line, and leaves the key to `worker-loop`. The client decodes a text as strict UTF-8 (0018). Raised as Q10 in the `worker-loop` proposal.

### The key of the summary file

- "The key of the input file" left the key of the summary file to `manager-core`, which writes it. The summary file has one JSON object per line (0017). Raised as Q12 in the `manager-core` proposal.

## Decision

- The text extracted from each image is always uploaded to S3, and the message contains only its S3 location.
- One bucket, with a fixed system prefix and a unique suffix. Inside it: a `jars` folder for the manager and worker JARs, and a `tasks/<task ID>` folder for each task, with the input file, a `texts` folder with a file per line, and the summary file.
- The client creates the bucket if it does not exist, and deletes its task folder after it has built the HTML. The cleanup script deletes whatever remains.
- If sending a done message fails because the response queue no longer exists, the manager deletes the task folder in S3.
- The summary file: one JSON line per image, sorted by line number, with the S3 location of the text and not the text itself, or the error description.
- The client downloads the texts and builds the HTML in the format of `samples/output-example.html`, and escapes every text before it inserts it into the HTML. The line of an image that failed: the image link from the input file and a short description of the exception (assignment p. 1).

### The bucket's namespace

- The bucket is created in the Global namespace, as in the experiment (`docs/experiments/aws-environment-test.md`). The new option, Account Regional namespace, is not used.

### The key of the input file

- The client uploads the input file, unchanged, to `tasks/<task ID>/input.txt`, whatever the file is named on the computer.
- The keys of the summary file and of the texts are set by the changes that write them (`manager-core` and `worker-loop`). The client does not need them: the done message gives the location of the summary file, the summary file gives the locations of the texts, and the client deletes its folder by the prefix `tasks/<task ID>/`.

### The key of a text object

- The worker uploads the text of a line to `tasks/<task ID>/texts/<line number>.txt`, with the line number in decimal and no leading zeros, for example `tasks/<task ID>/texts/7.txt`.
- The body is the text as UTF-8 bytes, with the content type `text/plain; charset=utf-8`.
- A second result for the same line overwrites the same key (0008).

### The key of the summary file

- The manager writes the summary file to `tasks/<task ID>/summary.jsonl`, as UTF-8, with the content type `text/plain; charset=utf-8`. Every line ends with a line break. A task with no lines has an empty file.

## Why

- Text in S3: one code path, no message size problem, and it matches the assignment's summary ("upload the extracted texts to S3").
- One bucket with a folder per task: isolation between tasks, simple deletion, and it matches the recommendation in the assignment p. 7.
- A summary with S3 locations: the manager does not download any text, and does not do more than it needs to — the assignment warns about this (assignment pp. 8–9).
- Escaping: OCR text can contain characters that break HTML.
- The manager deletes the task folder when the response queue no longer exists: the queue is deleted only when the client has finished successfully or when the cleanup script has run, so no one will read the files. Without this, after the client has received a done message from one manager and deleted the folder, the workers of a second manager would create it again, and the files would be left orphaned. A case that is not covered: a client that crashed before it received a response — the queue exists, the send succeeds, and the cleanup script cleans up.

### The bucket's namespace

- The Global namespace is the one that was tested, and the one that the examples of the course and of `code-examples/` assume: the name is unique in the whole of AWS, so it carries the unique suffix this decision already requires.
- The effect of the new option on names and on access from the code was not checked, and nothing in the assignment needs it.

### The key of the input file

- A fixed name is simple, and the manager does not depend on the user's file name.
- No character of a file name ends up in a key, and no file name can collide with `texts` or with the summary file.

### The key of a text object

- The line number identifies an image within a task (0005), so the key needs nothing else, and a repeated attempt overwrites its own object.
- `.txt` and the content type make the object readable in the console. UTF-8 is what the client decodes (0018).

### The key of the summary file

- `.jsonl` names the format, one JSON object per line; the content type makes the console show it as text.

## Options considered and rejected

- Text inside the message, with truncation: loses information.
- Text in the message if it is short and in S3 if it is long: two code paths.
- SQS Extended Client: an additional dependency that has to be explained.
- A bucket per task or per client: there is a limit on the number of buckets, and it does not suit a million clients.
- A summary in tab-separated columns: OCR text contains tabs and line breaks.
- The manager produces the HTML: contradicts the division of steps in the assignment (assignment p. 4, steps 11 and 16), and loads the manager.
- No summary file: deviates from the assignment.

### The bucket's namespace

- Account Regional namespace: a name that is unique only inside the account and the region, so the unique suffix might not be needed. Not tested, and a change in how the bucket is named and found from the code, which this assignment does not need. Can be tried later if the Global namespace causes a problem.

### The key of the input file

- The original file name, `tasks/<task ID>/<file name>`: easy to recognize in the console, but every character a file name can have ends up in a key, and a file named like the `texts` folder or the summary file would collide.

### The key of a text object

- No extension, `tasks/<task ID>/texts/7`: works the same, but the console does not show it as text.
- Leading zeros, `tasks/<task ID>/texts/00007.txt`, so that a listing is in line order: a fixed width limits the number of lines, and nothing lists the folder in order; the summary file gives the locations.

### The key of the summary file

- `summary.json`: the file is not one JSON document, so the name misleads.
- `summary.txt`: does not say that each line is JSON.

## Consequences

- A write to S3 per image, and a read from S3 per image at the client. At our scale the cost is negligible.

### The key of the input file

- The original file name is not seen in S3. The client's log has it.

### The key of a text object

- The manager copies the location from the OCR result into the summary file; it never builds the key itself.

### The key of the summary file

- The client does not depend on the key: it takes the location from the done message (0005).
