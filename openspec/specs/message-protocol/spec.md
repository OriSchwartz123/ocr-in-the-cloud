# message-protocol Specification

## Purpose
Defines the five message types that the local application, the manager and the workers exchange through SQS, their fields, and how each one is encoded as a JSON message body and decoded back.

## Requirements

### Requirement: Five message types with their fields

The system SHALL define exactly five message types: new task, image task, OCR result, done and `terminate` (decision 0005). The fields of each are in the requirement "The fields of each message type".

#### Scenario: The five types
- **WHEN** the message types of the system are listed
- **THEN** they are exactly new task, image task, OCR result, done and `terminate`

### Requirement: The fields of each message type

Each message type SHALL have the fields from decision 0005:
- New task: type, task ID, S3 location of the input file, queue URL of the response queue, worker-files-n, manager-clients-n.
- Image task: type, task ID, line number, link.
- OCR result: type, task ID, line number, link, success or error, and the S3 location of the text or the error description.

#### Scenario: Each message type carries its fields
- **WHEN** a message of any of the five types is created with valid values for all of its fields
- **THEN** each field can be read back with the value it was created with

### Requirement: The fields of the done message and of terminate

The other two message types SHALL have the fields from decision 0005:
- Done: type, task ID, and the S3 location of the summary file or an error description (0005, "A task that could not be processed").
- `terminate`: type, client ID.

#### Scenario: A done message and a terminate message carry their fields
- **WHEN** a done message and a `terminate` message are created with valid values for all of their fields
- **THEN** each field can be read back with the value it was created with

### Requirement: JSON message body with a type field

Every message SHALL be encoded as a JSON object that contains a field stating its message type, together with the fields of that type. A message body SHALL contain only the fields of its type; in particular, it SHALL never contain extracted text (0006) or credentials.

#### Scenario: Encoding states the type
- **WHEN** an image task message is encoded
- **THEN** the message body is a JSON object whose type field names the image task type, and which contains the task ID, the line number and the link

#### Scenario: Round trip for every type
- **WHEN** a message of any of the five types is encoded and the resulting message body is decoded
- **THEN** the decoded message has the same type and is equal, field by field, to the original message

### Requirement: Decoding returns the message type named in the body

Decoding a message body SHALL return a message of the type that its type field names, without the receiver knowing the type in advance. A receiver that expects one specific type, or one of several types, SHALL be able to request them, and decoding SHALL fail if the body names another type.

#### Scenario: Decoding without knowing the type
- **WHEN** a message body whose type field names the done type is decoded as a message of unknown type
- **THEN** the result is a done message

#### Scenario: Expected type does not match
- **WHEN** a message body whose type field names the `terminate` type is decoded as an image task
- **THEN** decoding fails with a message format error that names the expected type and the type that was found

#### Scenario: One of several expected types
- **WHEN** a `terminate` message body, and then an OCR result message body, are each decoded as either a new task or a `terminate` message
- **THEN** the first returns a `terminate` message, and the second fails with a message format error

### Requirement: Invalid message bodies fail with a clear error

Decoding SHALL fail with a message format error, and SHALL NOT return a partial message, when the body is not valid JSON, is a JSON value that is not an object (including `null`), has no type field, names an unknown type, lacks a required field, contains a field that its type does not define, or contains a value that is out of range. Creating a message with such values in code SHALL fail in the same way.

#### Scenario: Not JSON
- **WHEN** the message body `hello` is decoded
- **THEN** decoding fails with a message format error

#### Scenario: Unknown type
- **WHEN** a message body with a type field that names no known message type is decoded
- **THEN** decoding fails with a message format error that names the unknown type

#### Scenario: Missing required field
- **WHEN** a new task message body without the queue URL of the response queue is decoded
- **THEN** decoding fails with a message format error

#### Scenario: Unknown field
- **WHEN** an image task message body that also contains a field named `text` is decoded
- **THEN** decoding fails with a message format error

#### Scenario: Line number out of range
- **WHEN** an image task is created or decoded with line number 0
- **THEN** it fails with a message format error

#### Scenario: A JSON value that is not an object
- **WHEN** a message body that is an array (`[]`), a number (`123`), a string (`"x"`) or `true` is decoded
- **THEN** decoding fails with a message format error

#### Scenario: The JSON value null
- **WHEN** the message body `null` is decoded, with or without an expected message type
- **THEN** decoding fails with a message format error, and it does not return `null` and does not fail with any other kind of error, so that the consumer handles it as a message that fails to decode (0012)

### Requirement: Every consumer logs and deletes a message that fails to decode

Every consumer SHALL handle a received message whose body fails to decode, or whose type is not one its queue carries, by logging an error with the queue, the SQS message ID, the decoding error and the first 500 characters of the body; then deleting the message from the queue; then continuing to the next message. It SHALL send nothing for that message and SHALL NOT crash (0012).

#### Scenario: Manager, shared input queue
- **WHEN** the manager receives from the shared input queue a message whose body is `hello`
- **THEN** it logs the error with the queue, the SQS message ID, the decoding error and the body, deletes the message, sends no done message, and continues to receive

#### Scenario: Manager, a type the shared input queue does not carry
- **WHEN** the manager receives from the shared input queue a valid OCR result message
- **THEN** it handles it as a message that fails to decode: logs, deletes, and continues

#### Scenario: Manager, results queue
- **WHEN** the manager receives from its results queue an OCR result body with an unknown field
- **THEN** it logs the error, deletes the message, records no result for any line, and continues to receive

#### Scenario: Worker, worker queue
- **WHEN** a worker receives from its worker queue an image task body without a line number
- **THEN** it logs the error, deletes the message, sends no OCR result, runs no OCR, and continues to the next message

#### Scenario: Client, response queue
- **WHEN** the client receives from its response queue a done message body with a task ID that is not a UUID
- **THEN** it logs the error, deletes the message, and continues to wait for its done message

#### Scenario: Deleted on the first receive
- **WHEN** a message that fails to decode is received for the first time, with a receive count of 1
- **THEN** it is deleted on that receive, and is not received again

#### Scenario: Long body
- **WHEN** a message that fails to decode has a body of 10,000 characters
- **THEN** the log line contains only its first 500 characters

### Requirement: Task ID and client ID are UUIDs

The task ID and the client ID SHALL be UUIDs (0005). A value that is not a valid UUID SHALL be rejected when a message is created or decoded.

#### Scenario: Invalid task ID
- **WHEN** a done message body whose task ID is `abc` is decoded
- **THEN** decoding fails with a message format error

### Requirement: An image is identified by its line number

The line number SHALL be the 1-based number of the image's line in the input file, and SHALL be at least 1. Two image tasks of the same task with the same link but different line numbers SHALL be different messages (0005).

#### Scenario: Duplicate link on two lines
- **WHEN** two image tasks are created for the same task ID and the same link, with line numbers 3 and 7
- **THEN** the two messages are not equal, and each one keeps its own line number

### Requirement: OCR result is either success or error, never both

An OCR result SHALL be either a success, which carries the S3 location of the extracted text and no error description, or an error, which carries a non-empty error description and no S3 location of a text.

#### Scenario: Success result
- **WHEN** a success OCR result is created with an S3 location of a text
- **THEN** it reports success, returns that S3 location, and has no error description

#### Scenario: Error result
- **WHEN** an error OCR result is created with the error description `failed after 3 attempts`
- **THEN** it reports an error, returns that description, and has no S3 location of a text

#### Scenario: Both or neither
- **WHEN** an OCR result body that contains both an S3 location of a text and an error description, or neither of them, is decoded
- **THEN** decoding fails with a message format error

### Requirement: S3 locations name a bucket and a key

Every S3 location in a message SHALL consist of a non-empty bucket name and a non-empty object key.

#### Scenario: Empty key
- **WHEN** a done message is created with an S3 location whose key is empty
- **THEN** it fails with a message format error

### Requirement: worker-files-n and manager-clients-n are positive

The worker-files-n and manager-clients-n values in a new task SHALL be positive integers.

#### Scenario: Zero worker-files-n
- **WHEN** a new task message body with worker-files-n equal to 0 is decoded
- **THEN** decoding fails with a message format error

### Requirement: The names of the queues

Every queue name SHALL start with the system prefix `dsp-ocr` (0001). The shared input queue SHALL be `dsp-ocr-input`. The response queue of a client SHALL be `dsp-ocr-response-<task ID>`, with the task ID in its standard UUID form (0005). The worker queue of a manager SHALL be `dsp-ocr-worker-<manager ID>` and its results queue `dsp-ocr-results-<manager ID>`, with the manager ID a UUID in its standard form (0001).

#### Scenario: The response queue of a task
- **WHEN** the client with the task ID `123e4567-e89b-12d3-a456-426614174000` creates its response queue
- **THEN** the queue is named `dsp-ocr-response-123e4567-e89b-12d3-a456-426614174000`, which is 53 characters long

#### Scenario: The shared input queue
- **WHEN** any client creates or looks up the shared input queue
- **THEN** its name is `dsp-ocr-input`

#### Scenario: The queues of a manager
- **WHEN** the manager with the manager ID `123e4567-e89b-12d3-a456-426614174000` creates its queues
- **THEN** they are named `dsp-ocr-worker-123e4567-e89b-12d3-a456-426614174000` and `dsp-ocr-results-123e4567-e89b-12d3-a456-426614174000`

### Requirement: A queue name fits what SQS allows

Every queue name SHALL be at most 80 characters and contain only letters, digits, `-` and `_`, as SQS requires.

#### Scenario: The queues of a manager in a test run
- **WHEN** a test run with the run ID `a1b2c3d4` creates the results queue of a manager
- **THEN** its name is `dsp-ocr-test-a1b2c3d4-results-<manager ID>`, 66 characters long

### Requirement: The test queues have a prefix of their own

The AWS tests SHALL build their queue names in the same way as the product, but with the prefix `dsp-ocr-test-<run ID>`, where the run ID is new for each run. No AWS test SHALL create, read or delete a queue whose name starts with the system prefix followed by anything other than `-test-` (0001, P4).

#### Scenario: The input queue of a test run
- **WHEN** a test run with the run ID `a1b2c3d4` uses the shared input queue
- **THEN** it uses `dsp-ocr-test-a1b2c3d4-input`, and the real `dsp-ocr-input` is not touched

### Requirement: Queues are created with their visibility timeout

The shared input queue SHALL be created with a visibility timeout of 60 seconds. A response queue SHALL be created with the default visibility timeout of 30 seconds (0007). Creating a queue that already exists with the same attributes SHALL succeed and return its queue URL.

#### Scenario: Creating the shared input queue twice
- **WHEN** two clients, one after the other, create the shared input queue
- **THEN** both get the same queue URL, and the queue has a visibility timeout of 60 seconds

#### Scenario: A response queue
- **WHEN** a client creates its response queue
- **THEN** the queue has a visibility timeout of 30 seconds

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

### Requirement: Extending and releasing a message

A consumer SHALL be able to set the visibility timeout of a message that it has received to a given number of seconds, which extends it (0007). Setting it to 0 SHALL release the message, so that it can be received again at once (0007).

#### Scenario: Extend
- **WHEN** a consumer receives a message from a queue with a visibility timeout of 60 seconds, and sets the message's visibility timeout to 60 seconds after 40 seconds
- **THEN** the message is not received by any consumer for 60 seconds from the extension

#### Scenario: Release
- **WHEN** a consumer releases a message that it has received
- **THEN** the next receive from that queue returns the same message, with a receive count one higher

### Requirement: A message is sent as its JSON body

Sending a message SHALL send exactly the JSON message body of 0005, with no message attributes and no delay.

#### Scenario: Sending a new task
- **WHEN** a client sends a new task message
- **THEN** the message body in the queue decodes to an equal new task message, and the message has no message attributes

### Requirement: The worker queue is created with its visibility timeout

A worker queue SHALL be created, by the name its caller gives, with a visibility timeout of 60 seconds (0001, 0007). Creating it again with the same name SHALL succeed and return the same queue URL. A results queue SHALL be created with the default visibility timeout of 30 seconds, as a response queue is.

#### Scenario: A worker queue
- **WHEN** a worker queue is created
- **THEN** the queue has a visibility timeout of 60 seconds

#### Scenario: Created twice
- **WHEN** a worker queue is created twice with the same name
- **THEN** both calls return the same queue URL

#### Scenario: A results queue
- **WHEN** a results queue is created
- **THEN** the queue has a visibility timeout of 30 seconds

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
