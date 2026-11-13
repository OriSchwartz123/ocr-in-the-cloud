# message-protocol Specification

## Purpose
Defines the five message types that the local application, the manager and the workers exchange through SQS, their fields, and how each one is encoded as a JSON message body and decoded back.

## Requirements

### Requirement: Five message types with their fields

The system SHALL define exactly five message types, each with the fields from decision 0005:
- New task: type, task ID, S3 location of the input file, queue URL of the response queue, worker-files-n, manager-clients-n.
- Image task: type, task ID, line number, link.
- OCR result: type, task ID, line number, link, success or error, and the S3 location of the text or the error description.
- Done: type, task ID, S3 location of the summary file.
- `terminate`: type, client ID.

#### Scenario: Each message type carries its fields
- **WHEN** a message of any of the five types is created with valid values for all of its fields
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
