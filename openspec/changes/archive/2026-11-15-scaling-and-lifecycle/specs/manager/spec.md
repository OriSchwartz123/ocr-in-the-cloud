# Spec Delta

## MODIFIED Requirements

### Requirement: A terminate message sent after the launch shuts the manager down

On a `terminate` message sent at or after its launch time, the manager SHALL start its shutdown, then delete the message (0008); the shutdown SHALL follow the one procedure of the `lifecycle-and-cleanup` spec: stop receiving from the shared input queue; finish the tasks it has, terminating its workers before their done messages; delete its worker queue and results queue; and exit with status 0 (P1 of `manager-core`, 0008).

#### Scenario: Terminate with no active task
- **WHEN** a manager with no active task receives a `terminate` message sent after it started
- **THEN** it deletes the message, deletes its worker queue and results queue, and exits with status 0

#### Scenario: Terminate with an active task
- **WHEN** a manager with one active task receives a `terminate` message sent after it started
- **THEN** it receives no new task, terminates its workers once every result of the task has arrived, then sends the done message of the task, deletes its queues and exits with status 0

#### Scenario: A second new task during the shutdown
- **WHEN** a new task is in the shared input queue while the manager is shutting down
- **THEN** the manager does not receive it, and it stays in the queue

### Requirement: The manager on a local computer

With `environment=local`, the manager SHALL write no tags, run no heartbeat thread and no scaling thread, launch and terminate no instance, read no "marked for shutdown" tag and never shut down with no clients, and take the start of its process as its launch time (0022, "The manager on a local computer"). A `terminate` message SHALL still shut it down.

#### Scenario: A local run
- **WHEN** the manager starts with `environment=local` and `credentials=profile`
- **THEN** it makes no call to EC2 and to the metadata service, and serves its tasks as before

#### Scenario: Terminate on a local computer
- **WHEN** a local manager receives a `terminate` message sent after its process started
- **THEN** it finishes its tasks, terminates no instance, deletes its queues and exits with status 0
