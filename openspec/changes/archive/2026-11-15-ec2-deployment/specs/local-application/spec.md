## ADDED Requirements

### Requirement: The client launches a manager only when none is available

After it creates its response queue and before it sends its new task, the local application SHALL read the managers' tags, and SHALL launch a manager only when there is no available manager (0002, 0020). When there is an available manager, it SHALL NOT launch one, and SHALL only send its task to the shared input queue (0001).

#### Scenario: An available manager exists
- **WHEN** a client starts while an available manager is running
- **THEN** no instance is launched, and the new task is sent to the shared input queue

#### Scenario: No manager exists
- **WHEN** a client starts while no manager of the system is running, and the global instance cap has a free slot
- **THEN** it launches one manager, and then sends the new task to the shared input queue

### Requirement: The client uploads the JARs before it launches a manager

Before it launches a manager, the local application SHALL look for `manager.jar` and `worker.jar` in the folder of its own JAR, and upload each to `jars/` in the bucket when it is missing there or differs from the local file (0009, "Uploading the JARs"). When it launches no manager, it SHALL upload nothing.

#### Scenario: The JARs are missing in S3
- **WHEN** a client launches a manager, and `jars/` in the bucket is empty
- **THEN** `jars/manager.jar` and `jars/worker.jar` are uploaded before the manager is launched

#### Scenario: The JARs are the same
- **WHEN** a client launches a manager, and both objects in `jars/` are the same as the local files
- **THEN** nothing is uploaded

#### Scenario: An available manager
- **WHEN** a client finds an available manager
- **THEN** nothing is uploaded to `jars/`

### Requirement: A full system is reported

When there is no available manager and the global instance cap is full, the local application SHALL NOT launch an instance, SHALL delete its task folder and its response queue, print that the system is full and that the run should be tried again later, send `terminate` if it was given, and exit with status 1 (0003, 0020).

#### Scenario: The cap is full
- **WHEN** a client finds no available manager, and the system's instances already fill the global instance cap
- **THEN** no instance is launched, no new task is sent, the task folder and the response queue are deleted, the message says that the system is full and to try again later, and the exit status is 1

### Requirement: A failed manager launch is reported

When launching the manager fails, the local application SHALL delete its task folder and its response queue, print that the launch failed and that the run should be tried again later, send `terminate` if it was given, and exit with status 1 (0003, 0020).

#### Scenario: The launch call fails
- **WHEN** a client finds no available manager, has a free slot, and the launch request fails after the SDK's retries
- **THEN** no new task is sent, the task folder and the response queue are deleted, the message says that launching the manager failed and to try again later, and the exit status is 1

## MODIFIED Requirements

### Requirement: A permanent access failure stops the client

When any call fails with an error code of a permanent access failure, the local application SHALL stop as for expired credentials: print that AWS refused the credentials or the permissions, make no further call and no pause, send no `terminate`, and exit with status 1 (0020).

#### Scenario: The codes
- **WHEN** a call fails with `AccessDenied`, `AccessDeniedException`, `NotAuthorized`, `InvalidAccessKeyId`, `InvalidClientTokenId`, `SignatureDoesNotMatch` or `UnauthorizedOperation`
- **THEN** the run stops, and the message has the error code and says that `terminate` was not sent if it was given

#### Scenario: Permission denied while waiting
- **WHEN** a receive in the waiting loop fails with `AccessDeniedException`
- **THEN** the message says that AWS refused the credentials or the permissions, no pause is made and no further receive, no `terminate` is sent, and the exit status is 1

#### Scenario: Permission denied while a text is read
- **WHEN** the read of a text fails with `AccessDenied`
- **THEN** the HTML build stops, no output file is written, and the message is the one above

#### Scenario: Permission denied while launching a manager
- **WHEN** the launch request of a manager fails with `UnauthorizedOperation`
- **THEN** the run stops with the message above, and the exit status is 1
