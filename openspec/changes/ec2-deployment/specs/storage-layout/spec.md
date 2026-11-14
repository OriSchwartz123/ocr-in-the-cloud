## ADDED Requirements

### Requirement: The JARs are in the jars folder

The manager JAR and the worker JAR SHALL be the objects `jars/manager.jar` and `jars/worker.jar` in the bucket of the settings, and every startup of an instance SHALL download its component's JAR from there (0006, 0009, 0024).

#### Scenario: A worker instance starts up
- **WHEN** a worker instance starts up
- **THEN** it runs the object `jars/worker.jar` of the bucket of the settings as it is at that moment

#### Scenario: A new version of a JAR
- **WHEN** a new worker JAR was uploaded to `jars/worker.jar`, and a worker is launched after that
- **THEN** the new worker runs the new JAR, with no new machine image
