# 0007 — Message handling and failures

- Status: accepted

## Context

SQS delivers messages at-least-once, and a message that was not deleted returns to the queue after the visibility timeout. A worker that dies in the middle of a message must not lose it, and exceptions must be reported (assignment p. 3). An image can also crash the process itself.

## Decision

- Order at the worker: receive the message → process → upload the text to S3 → send the result → only then delete the message. At the manager: record the result and only then delete it; delete a task message only after sending the done message. At the client: delete the done message only after it has downloaded the summary file and built the HTML, and only then delete the response queue.
- Visibility timeout:
  - Worker queue: 60 seconds, and the worker extends it every 20 seconds during processing. Confirmed by the measurement of `ec2-deployment` (task 8.4, 2026-11-15): an ordinary image took 1 to 10 seconds of OCR on a `t3.micro` and on a `t3.small` (`docs/experiments/ec2-measurement.md`), so the 60 seconds and the extension every 20 seconds stay.
  - Shared input queue: 60 seconds, and the manager extends it every 20 seconds for each active task.
  - Results queues and response queues: the default, 30 seconds.
- Long polling of 20 seconds on every receive.
- An image that crashes a worker: the worker checks the message's receive count. If it is greater than 3, the worker does not process the image, immediately sends an error result "failed after 3 attempts", and deletes the message. In addition: checking the image size before OCR, and catching out-of-memory errors too, not only exceptions.
- A regular exception on an image: the worker recovers and continues to the next message (assignment p. 3). What it does with the message depends on the type of the error:
  - Permanent error (for example: a link that does not exist, no permission, the file is not an image, OCR failed on the content): the worker sends an error result with a short description, and deletes the message.
  - Transient error (for example: a timeout, a lost connection, a server error): the worker does not send a result and does not delete the message, and releases it immediately by setting its visibility timeout to 0. After 3 receives, the existing receive count check sends the final error result "failed after 3 attempts".
- An exception that is on neither list is treated as a transient error.
- The exact list of errors of each type is still open, and will be set according to the OCR experiment.

## Why

- Deleting after sending: a crash between sending and deleting creates a duplicate result, which is harmless because identification is by line number. Deleting before sending and then crashing loses the result, and the task will not finish.
- Deleting the done message only after building the HTML: the same principle as at the worker and the manager — delete only after processing.
- A short base time and a heartbeat that extends it: a failure is detected quickly, and long work is not harmed. Extending every third of the time, so that a single delay does not release a message by mistake. This is the recommendation in the visibility timeout documentation.
- Long polling: saves empty calls, that is, money.
- Receive count: an image that crashes the process would kill workers one after another, and the task would not finish. The assignment requires every image to appear in the output.
- An error result is never sent without deleting the message: the manager would record the line as finished, and a retry that succeeds would arrive after the summary file has already been sent.
- Error type: permanent errors finish immediately, and transient errors get another chance. Releasing with a visibility timeout of 0 lets the retry start right away instead of after the timeout.
- Unknown exception as transient: treating a permanent error as transient by mistake costs two unnecessary attempts; treating a transient error as permanent by mistake loses a result that could have succeeded. The receive count guarantees that it ends after 3 attempts.

## Options considered and rejected

- Dead-letter queue: the message moves to another queue, but the manager is still waiting for the line, and someone has to read that queue and report.
- A fixed, long visibility timeout without a heartbeat: a worker that died delays its image for the entire time.
- Every exception is final: a transient failure becomes an error in the output.
- No exception is final: a permanent error is processed three times for nothing.

## Consequences

- Duplicate results are possible, and harmless thanks to identification by line number.
- Extending with a heartbeat requires an additional thread in the worker.
- The final visibility timeout value depends on measurement.
- An image that failed three times will appear as an error, even if the failures were transient.
- Every receive must also request the receive count.
