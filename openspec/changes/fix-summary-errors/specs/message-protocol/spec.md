# Spec Delta

## MODIFIED Requirements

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
