## ADDED Requirements

### Requirement: The worker's tests use the shared test code

The tests of `worker` SHALL use the fakes of the SDK's clients and the AWS test run of `common`'s test code, through its test JAR with scope `test`, as the tests of `local-app` do. The runnable worker JAR SHALL NOT contain any class of that test code.

#### Scenario: The worker JAR
- **WHEN** the project is built and the classes in `worker.jar` are listed
- **THEN** no class of the test code of `common` is in it

#### Scenario: A local test of the loop
- **WHEN** `mvnw.cmd clean verify` is run on a computer with no AWS credentials and no network
- **THEN** the local tests of the worker loop run on the fakes and pass, and no AWS test of the worker runs
