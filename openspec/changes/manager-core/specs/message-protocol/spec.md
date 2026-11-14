# Spec Delta

## ADDED Requirements

### Requirement: The message types that each queue carries

Each queue SHALL carry only these message types (0005, 0012): the shared input queue, new task and `terminate`; a worker queue, image task; a results queue, OCR result; a response queue, done. A consumer SHALL give the receive method exactly the types of its queue.

#### Scenario: Both types of the shared input queue
- **WHEN** a new task message and a `terminate` message are received from the shared input queue
- **THEN** both are returned decoded, and neither is deleted as a message that fails to decode

#### Scenario: Another type in the shared input queue
- **WHEN** a done message is received from the shared input queue
- **THEN** it is logged and deleted as a message that fails to decode

### Requirement: A done message has a summary file or an error, never both

A done message SHALL carry either the S3 location of the summary file, or a non-empty error description of a task that could not be processed, and never both and never neither (0005). The field that does not apply SHALL NOT be written.

#### Scenario: A finished task
- **WHEN** a done message is created with the location of a summary file
- **THEN** it has no error description, and its body has no `errorDescription` field

#### Scenario: A task that failed
- **WHEN** a done message is created with the error description `input file not found: b/tasks/x/input.txt`
- **THEN** it has no summary file location, and its body has no `summaryFile` field

#### Scenario: Both or neither
- **WHEN** a done message body that contains both a summary file location and an error description, or neither of them, is decoded
- **THEN** decoding fails with a message format error

## MODIFIED Requirements

### Requirement: Five message types with their fields

The system SHALL define exactly five message types, each with the fields from decision 0005:
- New task: type, task ID, S3 location of the input file, queue URL of the response queue, worker-files-n, manager-clients-n.
- Image task: type, task ID, line number, link.
- OCR result: type, task ID, line number, link, success or error, and the S3 location of the text or the error description.
- Done: type, task ID, and the S3 location of the summary file or an error description (0005, "A task that could not be processed").
- `terminate`: type, client ID.

#### Scenario: Each message type carries its fields
- **WHEN** a message of any of the five types is created with valid values for all of its fields
- **THEN** each field can be read back with the value it was created with

### Requirement: The names of the queues

Every queue name SHALL start with the system prefix `dsp-ocr` (0001). The shared input queue SHALL be `dsp-ocr-input`. The response queue of a client SHALL be `dsp-ocr-response-<task ID>`, with the task ID in its standard UUID form (0005). The worker queue of a manager SHALL be `dsp-ocr-worker-<manager ID>` and its results queue `dsp-ocr-results-<manager ID>`, with the manager ID a UUID in its standard form (0001). Every name SHALL be at most 80 characters and contain only letters, digits, `-` and `_`, as SQS requires.

#### Scenario: The response queue of a task
- **WHEN** the client with the task ID `123e4567-e89b-12d3-a456-426614174000` creates its response queue
- **THEN** the queue is named `dsp-ocr-response-123e4567-e89b-12d3-a456-426614174000`, which is 53 characters long

#### Scenario: The shared input queue
- **WHEN** any client creates or looks up the shared input queue
- **THEN** its name is `dsp-ocr-input`

#### Scenario: The queues of a manager
- **WHEN** the manager with the manager ID `123e4567-e89b-12d3-a456-426614174000` creates its queues
- **THEN** they are named `dsp-ocr-worker-123e4567-e89b-12d3-a456-426614174000` and `dsp-ocr-results-123e4567-e89b-12d3-a456-426614174000`

#### Scenario: The queues of a manager in a test run
- **WHEN** a test run with the run ID `a1b2c3d4` creates the results queue of a manager
- **THEN** its name is `dsp-ocr-test-a1b2c3d4-results-<manager ID>`, 66 characters long

### Requirement: Every receive uses long polling and requests the receive count

Every receive from any queue SHALL wait up to 20 seconds for a message (long polling), SHALL ask for at most one message, and SHALL request the receive count of the message (0007) and its send time in SQS, `SentTimestamp`, by the AWS clock (0008).

#### Scenario: An empty queue
- **WHEN** a consumer receives from an empty queue
- **THEN** the call returns no message after about 20 seconds, and not at once

#### Scenario: The receive count of a message received twice
- **WHEN** a message is received, not deleted, released, and received again
- **THEN** the second receive reports a receive count of 2

#### Scenario: The send time
- **WHEN** a message is sent and then received
- **THEN** the receive reports the time at which SQS accepted the message, to the millisecond, and the same time on a second receive of that message

### Requirement: One receive method for every consumer

Every consumer SHALL receive through the same receive method. The consumer SHALL give the method the queue and the message types that the queue carries. The method SHALL return either nothing, or one decoded message with its receipt handle, its SQS message ID, its receive count and its send time. A message that fails to decode, or that has a type the queue does not carry, SHALL be logged and deleted as 0012 requires, and the method SHALL return nothing for it.

#### Scenario: A valid message
- **WHEN** a consumer receives a valid done message through the method, with the done type as the only type that its queue carries
- **THEN** it gets the done message, its receipt handle, its SQS message ID, a receive count of 1 and its send time

#### Scenario: A message that fails to decode
- **WHEN** the method receives the body `hello`
- **THEN** it logs the queue name, the SQS message ID, the decoding error and the body, deletes the message, and returns nothing

#### Scenario: A failure to delete a message that fails to decode
- **WHEN** deleting a message that failed to decode fails after the SDK's retries
- **THEN** the method throws the failure to its caller, and the message returns to the queue after its visibility timeout and is handled again
