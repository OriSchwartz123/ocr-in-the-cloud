# build-and-packaging Specification

## Purpose
Defines how the project is built and tested on a computer without Maven installed, and which runnable JARs the build produces for the local application, the manager and the worker.

## Requirements

### Requirement: Build without installing Maven

The project SHALL build and run its tests with one command of the Maven Wrapper at the repository root (`mvnw` on Linux, `mvnw.cmd` on Windows), on a computer that has a JDK of version 17 or later and no Maven installed. The wrapper SHALL download a fixed Maven version and verify its checksum.

#### Scenario: Clean build on Windows
- **WHEN** `mvnw.cmd verify` is run at the repository root on a computer with a JDK and without Maven
- **THEN** the wrapper downloads Maven, all modules compile, all tests pass, and the build succeeds

### Requirement: Four modules

The project SHALL consist of the modules `common`, `local-app`, `manager` and `worker` (0009). `local-app`, `manager` and `worker` SHALL each depend on `common`, and on no other module.

#### Scenario: Module list
- **WHEN** the build runs at the repository root
- **THEN** it builds exactly the four modules, `common` first

### Requirement: Java 17 bytecode

Every module SHALL be compiled for Java 17 (0009), also when the JDK that builds it is a later version.

#### Scenario: Built with a newer JDK
- **WHEN** the project is built with JDK 25
- **THEN** the class files are of the Java 17 version, and the JARs run on Java 17

### Requirement: One runnable JAR per component

The build SHALL produce `local-app.jar`, `manager.jar` and `worker.jar`, each containing its component's classes and all of their dependencies, and each runnable with `java -jar <jar>` without a classpath. `local-app.jar` is the `yourjar.jar` of the run command.

#### Scenario: Run the local application JAR
- **WHEN** `java -jar local-app.jar` is run with no arguments
- **THEN** the local application starts, and prints its usage line

#### Scenario: Run the manager and worker JARs
- **WHEN** `java -jar manager.jar` and `java -jar worker.jar` are run with no arguments
- **THEN** each one starts and exits with a settings error that names a missing key, and not with a class-loading error

### Requirement: Service files of dependencies are merged

When several dependencies contain a service registration file with the same name, the runnable JAR SHALL contain one such file with the entries of all of them (0011).

#### Scenario: Two dependencies register services under the same name
- **WHEN** the runnable JARs are built
- **THEN** each service registration file in a JAR lists the entries from every dependency that has that file

### Requirement: The JARs carry no credentials

No JAR, source file, settings example or build file SHALL contain AWS credentials, keys or session tokens.

#### Scenario: Scan before commit
- **WHEN** the repository is scanned for AWS access key IDs, secret keys and session tokens before a commit
- **THEN** nothing is found

### Requirement: SDK version from one place

The AWS SDK for Java v2 version SHALL be 2.57.0, set once for all modules (0009). No module SHALL depend on AWS SDK v1.

#### Scenario: Dependency tree
- **WHEN** the dependency tree of every module is listed
- **THEN** every AWS SDK artifact is of version 2.57.0, and no artifact has the group `com.amazonaws`

### Requirement: Build outputs are not committed

The build outputs, including every JAR, SHALL stay git-ignored. The wrapper SHALL work without a JAR of its own in the repository.

#### Scenario: Status after a build
- **WHEN** the project is built and `git status` is run
- **THEN** no build output appears as a new file

### Requirement: OCR dependencies only in the worker

The OCR library, Tesseract 5.5.3 through bytedeco 1.5.14 (0010), SHALL be a dependency of `worker` only (0009). `worker.jar` SHALL contain the native libraries of Tesseract and Leptonica for `windows-x86_64` and `linux-x86_64`, and for no other platform. The versions SHALL be set in one place for the whole project.

#### Scenario: Dependency tree of the other modules
- **WHEN** the dependency trees of `common`, `local-app` and `manager` are listed
- **THEN** none of them contains an artifact of the group `org.bytedeco`

#### Scenario: Platforms inside the worker JAR
- **WHEN** the contents of `worker.jar` are listed
- **THEN** it contains native libraries under `windows-x86_64` and `linux-x86_64`, and under no other platform

#### Scenario: The worker JAR runs OCR without installing anything
- **WHEN** `worker.jar` is run with valid settings and `ocr.tessdata` pointing to a folder with `eng.traineddata`, on a computer where Tesseract is not installed
- **THEN** it initializes the OCR engine and exits with status 0

### Requirement: The build does not need the language data or the internet in tests

The tests of the normal build SHALL NOT access the internet or AWS, and SHALL NOT need AWS credentials. The tests against AWS are separate, and run only on request (see "The AWS tests run only on request"). The tests that need `eng.traineddata` SHALL look for it in `tessdata/` at the repository root, then in the folder in the environment variable `TESSDATA_PREFIX`, and SHALL be skipped with a message that names both places if neither has it (0014). `eng.traineddata` SHALL stay git-ignored.

#### Scenario: Clean clone without the language data
- **WHEN** `mvnw.cmd verify` is run on a computer with no `tessdata/` folder and no `TESSDATA_PREFIX`
- **THEN** the build succeeds, the OCR tests are reported as skipped with a message, and the download and classification tests run and pass

#### Scenario: The language data at the repository root
- **WHEN** `mvnw.cmd verify` is run with `eng.traineddata` in `tessdata/` at the repository root
- **THEN** the OCR tests run and pass

#### Scenario: Status after a build with the language data
- **WHEN** the project is built with `eng.traineddata` in `tessdata/` and `git status` is run
- **THEN** neither the folder nor the file appears as a new file

#### Scenario: A computer with no AWS credentials
- **WHEN** `mvnw.cmd clean verify` is run on a computer with no AWS credentials file and no network
- **THEN** the build succeeds, every test that runs passes, and no AWS test is run

### Requirement: The AWS tests run only on request

The tests that call AWS SHALL run only through a command that asks for them by name, and never in `mvnw clean verify` (P3). They SHALL use the region from `config/app.properties` and the credentials of the standard credentials file. No key, secret or session token SHALL appear in a test, in the build files, in the command or in the test output.

#### Scenario: Asked for explicitly
- **WHEN** `mvnw.cmd -Paws-tests verify` is run with a valid `config/app.properties` and valid credentials
- **THEN** the AWS tests run against the region of the settings

#### Scenario: Not asked for
- **WHEN** `mvnw.cmd clean verify` is run
- **THEN** no AWS test runs, and none is reported as failed

### Requirement: The AWS tests leave nothing behind

Every queue and bucket that an AWS test creates SHALL have a name that starts with `dsp-ocr-test-<run ID>`, where the run ID is new for each run, and every object that it creates SHALL be in such a bucket (0001, P4). Every test SHALL delete what it created when it ends, also when it fails. A separate check SHALL fail if any queue or bucket whose name starts with `dsp-ocr-test-` exists, or any object in such a bucket, and SHALL list what it found.

#### Scenario: A test that fails
- **WHEN** an AWS test fails in the middle, after it created a queue and an object
- **THEN** the queue and the object are deleted when the test ends, and the failure is still reported

#### Scenario: The check after a run
- **WHEN** the leftovers check runs after the AWS tests
- **THEN** it finds no queue, no bucket and no object with the prefix `dsp-ocr-test-`, and passes

#### Scenario: A run that was killed
- **WHEN** an AWS test run is stopped before its cleanup, and the leftovers check runs
- **THEN** the check fails, and lists every queue and bucket with the prefix that is left

### Requirement: The SQS and S3 artifacts are dependencies of the shared module

The SDK's SQS and S3 artifacts SHALL be dependencies of `common`, of the version of the SDK set for the whole project (0009), so that every component gets them through `common`.

#### Scenario: Dependency tree of the shared module
- **WHEN** the dependency tree of `common` is listed
- **THEN** it contains `software.amazon.awssdk:sqs` and `software.amazon.awssdk:s3`, both of version 2.57.0

### Requirement: The worker's tests use the shared test code

The tests of `worker` SHALL use the fakes of the SDK's clients and the AWS test run of `common`'s test code, through its test JAR with scope `test`, as the tests of `local-app` do. The runnable worker JAR SHALL NOT contain any class of that test code.

#### Scenario: The worker JAR
- **WHEN** the project is built and the classes in `worker.jar` are listed
- **THEN** no class of the test code of `common` is in it

#### Scenario: A local test of the loop
- **WHEN** `mvnw.cmd clean verify` is run on a computer with no AWS credentials and no network
- **THEN** the local tests of the worker loop run on the fakes and pass, and no AWS test of the worker runs

### Requirement: The manager's tests use the shared test code

The tests of `manager` SHALL use the fakes of the SDK's clients and the AWS test run of `common`'s test code, through its test JAR with scope `test`, as the tests of `local-app` and `worker` do. The runnable manager JAR SHALL NOT contain any class of that test code.

#### Scenario: The manager JAR
- **WHEN** the project is built and the classes in `manager.jar` are listed
- **THEN** no class of the test code of `common` is in it

#### Scenario: A local test of the manager
- **WHEN** `mvnw.cmd clean verify` is run on a computer with no AWS credentials and no network
- **THEN** the local tests of the manager run on the fakes and pass, and no AWS test of the manager runs

### Requirement: The three JARs are copied to dist

The build SHALL copy `local-app.jar`, `manager.jar` and `worker.jar` to the folder `dist/` at the root of the repository, and git SHALL ignore that folder (0009, "Uploading the JARs"). The client is run from there, as `java -jar dist/local-app.jar`.

#### Scenario: After a build
- **WHEN** `mvnw.cmd clean verify` ends successfully
- **THEN** `dist/` holds the three JARs of that build, and `java -jar dist/local-app.jar` with no arguments prints the usage line

#### Scenario: Not committed
- **WHEN** `git status` is run after a build
- **THEN** nothing under `dist/` is listed
