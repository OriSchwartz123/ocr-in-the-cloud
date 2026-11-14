# Message protocol

The queues and messages of the system, as decided in `docs/decisions/`. Terms follow `docs/glossary.md`.

Applies to every queue: long polling of 20 seconds on every receive (0007). A message that fails to decode, or whose type the queue does not carry, is logged and deleted by its consumer on its first receive, and nothing is sent for it (0012).

## Part 1 — Queues

### Shared input queue

- Name: `dsp-ocr-input` (0001).
- How many: one, shared by all managers (0001).
- Created by: the client, if it does not exist, the same way it creates the bucket (0001).
- Written by: clients — new task messages and `terminate` messages (0005, 0008).
- Read by: managers. A manager receives a task only when it has free capacity (0001).
- Messages deleted by: the manager, and a task message only after it has sent the done message to the client (0001, 0007). A `terminate` message that was sent before the manager's instance was launched is deleted and ignored by the manager that receives it. A `terminate` message that was sent after the launch starts the manager's shutdown, and the manager deletes it after it has started the shutdown, so that it does not return to the queue (0008).
- Queue deleted by: only the cleanup script, because it is shared by all managers (0001).
- Visibility timeout: 60 seconds; the manager extends it every 20 seconds for each active task (0007).

### Worker queue

- Name: `dsp-ocr-worker-<manager ID>`, with the manager ID a UUID that the manager generates at startup (0001, "The names of the worker queue and the results queue").
- How many: one per manager (0001).
- Created by: the manager, when it starts up, before it launches workers (0001), through the shared method that sets the visibility timeout of 60 seconds (0001, "Creating the worker queue before the manager exists").
- Written by: the manager — image task messages (0005).
- Read by: the workers of that manager (0001).
- Messages deleted by: the worker, only after it has uploaded the text to S3 and sent the result; after it has sent an error result for a permanent error; or after it has sent the "failed after 3 attempts" error result when the receive count is greater than 3 (0007).
- Messages released by: the worker, on a transient error — it does not send a result and does not delete the message, and sets its visibility timeout to 0 so that it returns to the queue immediately (0007).
- Queue deleted by: the manager when it shuts down; a worker that discovers its manager is dead; or the cleanup script (0001, 0008).
- Visibility timeout: 60 seconds; the worker extends it every 20 seconds during processing, for at most 5 minutes per message (0007, 0021). An extension that fails because the message was already deleted or released, or because its receipt handle is not valid, is logged and ignored (0021). The final value will be set after measuring the OCR time per image in `ec2-deployment` (0007).

### Results queue

- Name: `dsp-ocr-results-<manager ID>` (0001, "The names of the worker queue and the results queue").
- How many: one per manager (0001).
- Created by: the manager, when it starts up, before it launches workers. Its queue URL is passed to the worker when the worker is launched (0001).
- Written by: the workers of that manager — OCR result messages (0005).
- Read by: the manager (0001).
- Messages deleted by: the manager, only after it has recorded the result (0007).
- Queue deleted by: the manager when it shuts down; a worker that discovers its manager is dead; or the cleanup script (0001, 0008).
- Visibility timeout: the default, 30 seconds (0007).

### Response queue

- Name: `dsp-ocr-response-<task ID>`, with the task ID in its standard string form (0001, 0005).
- How many: one per client (0001).
- Created by: the client, before it sends a task. Its name is based on the client's UUID (0001, 0005).
- Written by: the manager — done messages (0005). If sending fails because the queue no longer exists, the manager ignores the error and does not crash: a task can reach two managers because of at-least-once delivery, and the client deletes its response queue after the first done message (0001). In that case the manager also deletes the task folder in S3, because no one will read the files (0006).
- Read by: the client that created it, until it receives the first done message (0001).
- Messages deleted by: the client — it deletes the done message only after it has downloaded the summary file and built the HTML; only then does it delete the queue (0007).
- Queue deleted by: the client, after it has received a response; the cleanup script deletes queues left over by clients that crashed, by name prefix (0001).
- Visibility timeout: the default, 30 seconds (0007).

## Part 2 — Message types

Applies to every message: the message body is JSON, with a field that states the message type. The message classes are in a shared module used by all components (0005). A body with a field that its type does not define is rejected, so every component must come from the same build. Task IDs and client IDs are UUIDs in the standard string form.

### New task

- Queue: shared input queue.
- Sender: client.
- Receiver: a manager.
- Wire name (the `type` value): `new-task`.
- Fields:
  - type (`type`)
  - task ID (`taskId`)
  - S3 location of the input file (`inputFile`: `{bucket, key}`)
  - queue URL of the client's response queue (`responseQueueUrl`)
  - worker-files-n (`workerFilesN`)
  - manager-clients-n (`managerClientsN`)

### Image task

- Queue: the manager's worker queue.
- Sender: manager.
- Receiver: a worker of that manager.
- Wire name (the `type` value): `image-task`.
- Fields:
  - type (`type`)
  - task ID (`taskId`)
  - line number in the input file (`lineNumber`)
  - link to the image (`link`)

### OCR result

- Queue: the manager's results queue.
- Sender: worker.
- Receiver: the manager.
- Wire name (the `type` value): `ocr-result`.
- Fields:
  - type (`type`)
  - task ID (`taskId`)
  - line number (`lineNumber`)
  - link (`link`)
  - success or error (`success`, true or false)
  - S3 location of the text (`textLocation`: `{bucket, key}`, only on success), or error description (`errorDescription`, only on error); the field that does not apply is not written
- Sent with an error only for a permanent error or after 3 receives; on a transient error the worker sends nothing (0007).

### Done

- Queue: the client's response queue.
- Sender: manager.
- Receiver: client.
- Wire name (the `type` value): `done`.
- Fields:
  - type (`type`)
  - task ID (`taskId`)
  - S3 location of the summary file (`summaryFile`: `{bucket, key}`), or error description (`errorDescription`) when the manager could not process the task; exactly one of the two, and the field that does not apply is not written (0005, "A task that could not be processed")

### `terminate`

- Queue: shared input queue (0008: with a shared input queue, the message reaches only one manager).
- Sender: client.
- Receiver: a manager.
- Wire name (the `type` value): `terminate`.
- Fields:
  - type (`type`)
  - client ID (`clientId`): the client's task ID (0005, "The client ID").
- Handling: a manager that receives a `terminate` message that was sent before its instance was launched deletes the message and ignores it. The comparison is between the send time of the message in SQS and the launch time of the instance in EC2, both by the AWS clock. A `terminate` message that was sent after the launch starts the manager's shutdown, and the manager deletes it after it has started the shutdown (0008).
- Kept only because the assignment defines that the client sends a termination message to the manager (assignment p. 2); the "marked for shutdown" tag alone already reaches every manager (0008).
