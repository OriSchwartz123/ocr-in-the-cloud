# Spec Delta

## MODIFIED Requirements

### Requirement: A failure that will not change stops the worker

When a call to SQS, S3 or EC2 fails because the worker queue or the results queue does not exist, because the credentials have expired, or because of a permanent access failure (0020), the worker SHALL log one message that names the reason, stop every thread without finishing its message, and exit with status 1 (0021). An error of a receipt handle SHALL NOT stop the worker. The EC2 call is the read of its manager's heartbeat (`lifecycle-and-cleanup`, 0008).

#### Scenario: The worker queue was deleted
- **WHEN** a receive fails because the worker queue does not exist
- **THEN** the worker logs that its manager's queues are gone, makes no further call, and exits with status 1

#### Scenario: Expired credentials
- **WHEN** sending a result fails with the code `ExpiredToken`
- **THEN** the worker logs that the credentials have expired, makes no further call, and exits with status 1

#### Scenario: EC2 refuses the read of the heartbeat
- **WHEN** the read of the manager's instance fails with `UnauthorizedOperation`
- **THEN** the worker logs that AWS refused its access, makes no further call, and exits with status 1
