# 0012 — Messages that fail to decode

- Status: accepted

## Context

Every message body is JSON with a type field, and decoding rejects a body that is not valid JSON, names an unknown type, lacks a required field, or contains a field its type does not define (0005, 0011). 0007 decides what a consumer does with a message it decoded but could not process. It does not decide what a consumer does with a message it cannot decode at all. Such a message cannot be processed: the consumer does not know its task ID or line number, so it cannot send an error result for it either. If it is not deleted, SQS delivers it again after every visibility timeout, forever.

### A done message of another task

- A response queue belongs to one client (0001), so a done message whose task ID is not the client's is a bug. It decodes, and its type is one the response queue carries, so the rule above does not cover it. Raised as Q8 in the `sqs-s3-plumbing` proposal.

## Decision

- Every consumer — the manager on the shared input queue and on its results queue, the worker on its worker queue, and the client on its response queue — handles a message that fails to decode the same way:
  1. Logs an error with the queue, the SQS message ID, the decoding error, and the message body cut to its first 500 characters.
  2. Deletes the message from the queue.
  3. Sends nothing for it (no result, no response), does not crash, and continues to the next message.
- A message whose body is valid but whose type is not one that the queue carries — for example, an OCR result in the shared input queue, which carries only new task and `terminate` messages — counts as a message that fails to decode.
- This is checked before the receive count (0007): a message that fails to decode is deleted on its first receive.

### A done message of another task

- The client handles a valid done message whose task ID is not its own like a message that fails to decode: it logs an error with the queue, the SQS message ID, both task IDs and the body cut to 500 characters, deletes the message, sends nothing for it, and keeps waiting for its own done message.

## Why

- Delete: decoding is deterministic, so a body that failed once fails on every receive. Not deleting it means an endless cycle of receives, each a paid SQS call and wasted time for the consumer.
- Log the body: once deleted, the message is gone; the log is the only record from which the bug can be found. 500 characters are enough to see the type and the fields; messages never contain extracted text (0006), so a valid message is shorter than that.
- One rule for every consumer: one behavior to explain and to test.

### A done message of another task

- The same reason as for a message that fails to decode: the client can never use it, and if it is kept it returns after every visibility timeout, forever.
- One rule and one log line for every message the client cannot use.

## Options considered and rejected

- Not deleting, and letting the receive count end it: the "failed after 3 attempts" error result (0007) needs a task ID and a line number, which an undecodable message does not provide; the message would return forever.
- Releasing it (visibility timeout 0), as for a transient error: the error is not transient, so it would return immediately and forever.
- Dead-letter queue: rejected in 0007 for the same reasons; someone would have to read that queue, and nothing could be done with the message there either.

### A done message of another task

- Stopping the client with an error: the bug is seen at once, but the client's own done message may still arrive.
- Leaving it without deleting it: it returns after every visibility timeout, forever.

## Consequences

- All components come from one build, so a message that fails to decode means a bug, or a component from another version. If such a message belonged to a task, that task will never finish: an image task that is deleted leaves its line without a result, and a deleted done message leaves its client waiting. The error in the log is how this is found.
- Components of different versions running together would turn every message between them into a message that fails to decode. Running the cleanup script between versions, before uploading new JARs, prevents this (0008).

### A done message of another task

- Implemented in `client-aws-wiring`, with the client's waiting loop.
