# Spec Delta

## ADDED Requirements

### Requirement: The names of the queues

Every queue name SHALL start with the system prefix `dsp-ocr` (0001). The shared input queue SHALL be `dsp-ocr-input`. The response queue of a client SHALL be `dsp-ocr-response-<task ID>`, with the task ID in its standard UUID form (0005). Every name SHALL be at most 80 characters and contain only letters, digits, `-` and `_`, as SQS requires.

#### Scenario: The response queue of a task
- **WHEN** the client with the task ID `123e4567-e89b-12d3-a456-426614174000` creates its response queue
- **THEN** the queue is named `dsp-ocr-response-123e4567-e89b-12d3-a456-426614174000`, which is 53 characters long

#### Scenario: The shared input queue
- **WHEN** any client creates or looks up the shared input queue
- **THEN** its name is `dsp-ocr-input`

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

Every receive from any queue SHALL wait up to 20 seconds for a message (long polling), SHALL ask for at most one message, and SHALL request the receive count of the message (0007).

#### Scenario: An empty queue
- **WHEN** a consumer receives from an empty queue
- **THEN** the call returns no message after about 20 seconds, and not at once

#### Scenario: The receive count of a message received twice
- **WHEN** a message is received, not deleted, released, and received again
- **THEN** the second receive reports a receive count of 2

### Requirement: One receive method for every consumer

Every consumer SHALL receive through the same receive method. The consumer SHALL give the method the queue and the message types that the queue carries. The method SHALL return either nothing, or one decoded message with its receipt handle, its SQS message ID and its receive count. A message that fails to decode, or that has a type the queue does not carry, SHALL be logged and deleted as 0012 requires, and the method SHALL return nothing for it.

#### Scenario: A valid message
- **WHEN** a consumer receives a valid done message through the method, with the done type as the only type that its queue carries
- **THEN** it gets the done message, its receipt handle, its SQS message ID and a receive count of 1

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
