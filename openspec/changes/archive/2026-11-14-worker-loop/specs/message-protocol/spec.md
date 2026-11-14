## ADDED Requirements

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
