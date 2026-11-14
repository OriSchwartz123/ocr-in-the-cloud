# 0005 — Messages and IDs

- Status: accepted

## Context

The assignment defines what each of the four messages contains (assignment p. 3), but not the encoding and not additional fields. Our design adds routing fields. IDs that are unique across clients on different computers are needed, and an input file can contain a duplicate link.

### The client ID

- The `terminate` message carries a client ID, and the decision above says that each client generates one UUID, used for the name of its response queue and for the task ID. Whether the client ID is that UUID or another one was not said. Raised as Q1 in the `client-aws-wiring` proposal.

## Decision

- The message body is JSON, with a field that states the message type. The message classes are in a shared module used by all components.
- The fields, by type:
  - New task (client → manager): type, task ID, S3 location of the input file, queue URL of the client's response queue, worker-files-n, manager-clients-n.
  - Image task (manager → worker): type, task ID, line number in the input file, link to the image.
  - OCR result (worker → manager): type, task ID, line number, link, success or error, S3 location of the text or error description.
  - Done (manager → client): type, task ID, S3 location of the summary file.
  - `terminate` (client → manager): type, client ID.
- Each client generates a UUID when it starts up, which is used for the name of its response queue and for the task ID.
- An image within a task is identified by its line number in the input file.

### The client ID

- The client ID is the same UUID as the task ID. A run of the client has one ID.

## Why

- JSON: readable, easy to extend, and messages can be viewed in the console while debugging.
- UUID: no coordination between clients is needed, and the probability of a collision of a random 128-bit ID is negligible.
- Line number: a link that appears twice gets two lines in the output, as in the input; the manager knows the task has finished when there is a result for every line; a duplicate result only updates the same line; the order in the output is preserved.

### The client ID

- One ID per run: the log, the response queue, the task folder and the `terminate` message of a run all share it.
- A client submits exactly one task (the command line has one input file), so a separate client ID could never be told apart from the task ID.
- The manager does not need the two to differ: it decides about a `terminate` message by its send time and its own launch time (0008).

## Options considered and rejected

- SQS message attributes: a limit of ten attributes, and the information is split.
- Text with delimiters: OCR text and links can contain the delimiter character.
- Identifying an image by its link: complicates checking that the task has finished when a link appears twice.

### The client ID

- A separate UUID, generated together with the task ID: keeps the two terms apart for a client that submits more than one task, which does not happen.

## Consequences

- A dependency on a JSON library.
- The same image may be processed twice if the link appears twice.

### The client ID

- The fields of the messages do not change: `taskId` and `clientId` stay, and in one run they hold the same value.
