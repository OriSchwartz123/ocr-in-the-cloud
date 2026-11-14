## ADDED Requirements

### Requirement: The manager's instance ID and launch time on EC2

On EC2 the manager SHALL get its instance ID from the instance metadata service, and its launch time from the `LaunchTime` of its instance in EC2, once, at startup (0022, "The source of the launch time on EC2").

#### Scenario: Startup on EC2
- **WHEN** a manager starts on EC2
- **THEN** its log names its instance ID and the `LaunchTime` of that instance as its launch time

### Requirement: The manager on a local computer

With `environment=local`, the manager SHALL write no tags, run no heartbeat thread and no scaling thread, launch no instance, and take the start of its process as its launch time (0022, "The manager on a local computer").

#### Scenario: A local run
- **WHEN** the manager starts with `environment=local` and `credentials=profile`
- **THEN** it makes no call to EC2 and to the metadata service, and serves its tasks as before

## MODIFIED Requirements

### Requirement: A terminate message sent before the launch is ignored

A `terminate` message whose send time in SQS is before the manager's launch time SHALL be deleted and ignored (0008). On a local computer the launch time SHALL be the moment the manager process started, by the computer's clock (0022). On EC2 it SHALL be the `LaunchTime` of the manager's instance, by the AWS clock (0008, 0022). A message sent at the launch time itself SHALL count as sent after it.

#### Scenario: A terminate left from an earlier run
- **WHEN** a `terminate` message was sent to the shared input queue before the manager started, and the manager receives it
- **THEN** the manager deletes it, logs that it was ignored, and goes on receiving tasks

#### Scenario: The launch time is logged
- **WHEN** the manager has started
- **THEN** its log names its launch time, and no message was sent to any queue to get it

#### Scenario: A terminate sent while the instance boots
- **WHEN** a manager is launched on EC2, and a `terminate` message is sent after its instance was launched and before the manager process started
- **THEN** the manager shuts down by the procedure of a `terminate` sent after the launch

#### Scenario: A terminate sent before the instance was launched
- **WHEN** a `terminate` message was sent more than one second before the manager's instance was launched on EC2, and the manager receives it
- **THEN** the manager deletes it, logs that it was ignored, and goes on receiving tasks

### Requirement: A failure that will not change stops the manager

When its worker queue, its results queue or the shared input queue does not exist, or its credentials have expired, or AWS refuses its access, the manager SHALL stop every thread, log one message that names the reason, and exit with status 1 (0022). A missing response queue and an error of a receipt handle SHALL never be such a failure.

#### Scenario: The results queue was deleted
- **WHEN** a receive from the results queue fails with `QueueDoesNotExist`
- **THEN** the manager logs that the results queue does not exist and exits with status 1, without deleting any task message

#### Scenario: The shared input queue was deleted
- **WHEN** a receive from the shared input queue fails with `QueueDoesNotExist`
- **THEN** the manager logs that the shared input queue does not exist and exits with status 1

#### Scenario: Expired credentials
- **WHEN** a call fails with `ExpiredToken`
- **THEN** the manager logs that the credentials have expired and exits with status 1

#### Scenario: EC2 refuses a call
- **WHEN** a call to EC2 fails with `UnauthorizedOperation`
- **THEN** the manager logs that AWS refused its access and exits with status 1 (0020)
