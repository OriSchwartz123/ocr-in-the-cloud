# 0005 — Messages and IDs

- Status: accepted

## Context

The assignment defines what each of the four messages contains (assignment p. 3), but not the encoding and not additional fields. Our design adds routing fields. IDs that are unique across clients on different computers are needed, and an input file can contain a duplicate link.

### The client ID

- The `terminate` message carries a client ID, and the decision above says that each client generates one UUID, used for the name of its response queue and for the task ID. Whether the client ID is that UUID or another one was not said. Raised as Q1 in the `client-aws-wiring` proposal.

### A task that could not be processed

- The done message carried only the location of the summary file, so the manager had no way to tell a client that its task could not be processed, for example because its input file does not exist. Raised as Q14.1 in the `manager-core` proposal.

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

### A task that could not be processed

- The done message (manager → client) carries exactly one of the S3 location of the summary file (`summaryFile`) and an error description (`errorDescription`), as the OCR result carries a location or an error. The field that does not apply is not written. A message with both, or neither, fails to decode.
- When it is sent is decided in 0022 ("An input file that cannot be read"); what the client does with it in 0020 ("A done message with an error").

## Why

- JSON: readable, easy to extend, and messages can be viewed in the console while debugging.
- UUID: no coordination between clients is needed, and the probability of a collision of a random 128-bit ID is negligible.
- Line number: a link that appears twice gets two lines in the output, as in the input; the manager knows the task has finished when there is a result for every line; a duplicate result only updates the same line; the order in the output is preserved.

### The client ID

- One ID per run: the log, the response queue, the task folder and the `terminate` message of a run all share it.
- A client submits exactly one task (the command line has one input file), so a separate client ID could never be told apart from the task ID.
- The manager does not need the two to differ: it decides about a `terminate` message by its send time and its own launch time (0008).

### A task that could not be processed

- One message type for the end of a task, whether it succeeded or not; the client already waits for it.
- The same rule of exactly one of two fields as the OCR result, checked when the message is created.

## Options considered and rejected

- SQS message attributes: a limit of ten attributes, and the information is split.
- Text with delimiters: OCR text and links can contain the delimiter character.
- Identifying an image by its link: complicates checking that the task has finished when a link appears twice.

### The client ID

- A separate UUID, generated together with the task ID: keeps the two terms apart for a client that submits more than one task, which does not happen.

### A task that could not be processed

- A new message type `task-failed`, carried by the response queue beside the done message: the done message stays as it is, but there is one more type, and the client waits for two.
- A summary file with one error line: no change to the protocol, but the output looks like a normal run, and the client exits with status 0.

## Consequences

- A dependency on a JSON library.
- The same image may be processed twice if the link appears twice.

### The client ID

- The fields of the messages do not change: `taskId` and `clientId` stay, and in one run they hold the same value.

### A task that could not be processed

- The done message has one more, optional field. The message types stay five.
