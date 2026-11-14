# Spec Delta

## MODIFIED Requirements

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

## ADDED Requirements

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
