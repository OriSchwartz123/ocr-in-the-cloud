## ADDED Requirements

### Requirement: The JARs are in the jars folder

The manager JAR and the worker JAR SHALL be the objects `jars/manager.jar` and `jars/worker.jar` in the bucket of the settings, and every startup of an instance SHALL download its component's JAR from there (0006, 0009, 0024).

#### Scenario: A worker instance starts up
- **WHEN** a worker instance starts up
- **THEN** it runs the object `jars/worker.jar` of the bucket of the settings as it is at that moment

#### Scenario: A new version of a JAR
- **WHEN** a new worker JAR was uploaded to `jars/worker.jar`, and a worker is launched after that
- **THEN** the new worker runs the new JAR, with no new machine image

### Requirement: The logs of the instances

The log of every instance's process SHALL be the object `logs/<role>-<instance ID>.log` in the bucket of the settings, where the role is `manager` or `worker` (0024).

#### Scenario: A worker's log
- **WHEN** the process of the worker on the instance `i-0abc` exits, and the upload succeeds
- **THEN** the bucket has the object `logs/worker-i-0abc.log` with the output of that process
