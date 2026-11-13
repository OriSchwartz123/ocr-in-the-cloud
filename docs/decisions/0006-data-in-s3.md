# 0006 — Data in S3

- Status: accepted

## Context

According to the assignment, the texts are uploaded to S3 (assignment p. 1), the manager produces a summary file and the client produces HTML (assignment p. 4). An SQS message has a size limit. The assignment recommends a dedicated bucket (assignment p. 7).

## Decision

- The text extracted from each image is always uploaded to S3, and the message contains only its S3 location.
- One bucket, with a fixed system prefix and a unique suffix. Inside it: a `jars` folder for the manager and worker JARs, and a `tasks/<task ID>` folder for each task, with the input file, a `texts` folder with a file per line, and the summary file.
- The client creates the bucket if it does not exist, and deletes its task folder after it has built the HTML. The cleanup script deletes whatever remains.
- If sending a done message fails because the response queue no longer exists, the manager deletes the task folder in S3.
- The summary file: one JSON line per image, sorted by line number, with the S3 location of the text and not the text itself, or the error description.
- The client downloads the texts and builds the HTML in the format of `samples/output-example.html`, and escapes every text before it inserts it into the HTML. The line of an image that failed: the image link from the input file and a short description of the exception (assignment p. 1).

### The bucket's namespace

- The bucket is created in the Global namespace, as in the experiment (`docs/experiments/aws-environment-test.md`). The new option, Account Regional namespace, is not used.
## Why

- Text in S3: one code path, no message size problem, and it matches the assignment's summary ("upload the extracted texts to S3").
- One bucket with a folder per task: isolation between tasks, simple deletion, and it matches the recommendation in the assignment p. 7.
- A summary with S3 locations: the manager does not download any text, and does not do more than it needs to — the assignment warns about this (assignment pp. 8–9).
- Escaping: OCR text can contain characters that break HTML.
- The manager deletes the task folder when the response queue no longer exists: the queue is deleted only when the client has finished successfully or when the cleanup script has run, so no one will read the files. Without this, after the client has received a done message from one manager and deleted the folder, the workers of a second manager would create it again, and the files would be left orphaned. A case that is not covered: a client that crashed before it received a response — the queue exists, the send succeeds, and the cleanup script cleans up.

### The bucket's namespace

- The Global namespace is the one that was tested, and the one that the examples of the course and of `code-examples/` assume: the name is unique in the whole of AWS, so it carries the unique suffix this decision already requires.
- The effect of the new option on names and on access from the code was not checked, and nothing in the assignment needs it.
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
## Consequences

- A write to S3 per image, and a read from S3 per image at the client. At our scale the cost is negligible.
