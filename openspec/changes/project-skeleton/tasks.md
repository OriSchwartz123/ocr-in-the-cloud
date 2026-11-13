# Tasks

All tasks run locally; none needs an AWS account (assignment p. 5).

## 1. Maven Wrapper and the module structure

- [ ] 1.1 Download `maven-wrapper-distribution` 3.3.4 (`only-script`) from Maven Central into a scratch folder, copy `mvnw` and `mvnw.cmd` to the repository root, and write `.mvn/wrapper/maven-wrapper.properties` with `distributionType=only-script`, the Apache Maven 3.9.16 `distributionUrl`, and its `distributionSha256Sum` computed from the downloaded zip and checked against the checksum published on Maven Central (design D3). Verify: the files exist and no JAR was added.
- [ ] 1.2 Add `mvnw text eol=lf` and `*.cmd text eol=crlf` to `.gitattributes` (design D3). Verify: `git ls-files --eol mvnw mvnw.cmd` shows `lf` and `crlf`.
- [ ] 1.3 Create the root `pom.xml` (aggregator and parent): coordinates `dsp.ocr`, the four modules, `maven.compiler.release` 17, UTF-8, the three BOMs and the SLF4J version in `dependencyManagement`, and the pinned plugins in `pluginManagement`, including the shade configuration with `ServicesResourceTransformer` and the signature filter (design D1, D2, D4).
- [ ] 1.4 Create the `pom.xml` of `common`, `local-app`, `manager` and `worker` with the dependencies of design D2; the three runnable modules activate the shade plugin with their main class and `finalName` (design D4). Add a placeholder main class in each runnable module that only logs its name. Verify: `mvnw.cmd verify` succeeds on Windows with no Maven installed and builds the four modules, `common` first; `local-app/target/local-app.jar`, `manager/target/manager.jar` and `worker/target/worker.jar` exist and each runs with `java -jar`.
- [ ] 1.5 Verify the build requirements of the `build-and-packaging` spec: `javap -v` on a compiled class shows major version 61 (Java 17); `mvnw.cmd dependency:tree` shows only AWS SDK 2.57.0 artifacts, if any, and no `com.amazonaws`; `git status` after the build shows no new build output.

## 2. Messages in `common`

- [ ] 2.1 Add `MessageFormatException` and `S3Location` with its validation, and unit tests for an empty bucket and an empty key (spec `message-protocol`, "S3 locations name a bucket and a key").
- [ ] 2.2 Add the sealed interface `Message` and the five records with their validation, the Jackson type field and the wire names of design D5, including the `OcrResult.success` and `OcrResult.error` factory methods. Verify with unit tests for every scenario of creation in the `message-protocol` spec: fields read back, line number 0, n value 0, success and error results, two image tasks with the same link on lines 3 and 7.
- [ ] 2.3 Add `MessageCodec` with the shared `ObjectMapper` configured as in design D5. Verify with unit tests: a round trip for each of the five types; the image task body contains `"type":"image-task"` and its three fields; decoding without knowing the type returns a done message; every invalid-body scenario of the spec (`hello`, unknown type, missing response queue URL, unknown field `text`, task ID `abc`, OCR result with both or neither of text location and error description, expected type that does not match) fails with `MessageFormatException`.
- [ ] 2.4 Add `MessageCodec.decodeOneOf` and make `decode(String, Class<T>)` and `decodeOneOf` reject a valid message of a type that was not requested (design D5, D8). Verify with unit tests: a `terminate` body decoded as one of new task or `terminate` returns a `terminate` message; an OCR result body decoded the same way fails with `MessageFormatException`.
- [ ] 2.5 Add `DecodeFailure.logLine` (design D8, 0012). Verify with unit tests: the line contains the queue name, the SQS message ID, the decoding error and the body; a body of 10,000 characters appears cut to its first 500; a body of fewer than 500 characters appears whole.
- [ ] 2.6 Add a test that encodes and decodes messages from several threads at the same time with one `MessageCodec`, and checks every result (design, "Scalability and threads"). Verify: the test passes.
- [ ] 2.7 Add the wire names (type values and field names) to the message types section of `docs/message-protocol.md`, and the settings classes to the "Shared module" section of `docs/architecture.md`. Verify: the names in the documents match the ones in the code and in design D5.

## 3. Settings in `common`

- [ ] 3.1 Add `SettingsException`, the `Settings` record with `perManagerWorkerCap()`, and the shared validation of design D6. Verify with unit tests for every validation scenario of the `system-settings` spec: all keys valid; `ami.id` missing; the unknown key `aws_secret_access_key`, with a check that the error does not contain its value; `my bucket`; `eu-west-1`; caps of 20 and `nine`, and also 3 and 4; a cap of 9 gives a per-manager worker cap of 6.
- [ ] 3.2 Add `SettingsLoader.fromFile` and `SettingsLoader.fromArguments`. Verify with unit tests that use a temporary folder: a valid file; a missing file, with the message that says to copy the example; arguments with no `=`; `s3.bucket` given twice.
- [ ] 3.3 Add `SettingsLoader.toArguments`. Verify with a unit test of the round trip file → settings → arguments → settings, which gives equal settings.
- [ ] 3.4 Update `config/app.properties.example` to the six keys with empty values and a comment per key (what it is, and the allowed values for the region and the cap), and keep the line that says credentials never go there. Verify: loading the example file fails with a settings error for a missing value, and a credentials scan of the file finds nothing.

## 4. Entry points

- [ ] 4.1 Add `LocalAppArguments` and its parser in `local-app`. Verify with unit tests for every scenario of the `local-application-cli` spec: four arguments, five with `terminate`, three arguments, `terminat`, worker-files-n 0, manager-clients-n `two`, `missing.txt`.
- [ ] 4.2 Replace the placeholder main classes with `LocalApplication`, `Manager` and `Worker` as in design D7: `run` returns the exit status, arguments are validated first in the local application, then the settings are loaded, logged, and `run` returns 0. Add `simplelogger.properties` to each runnable module. Verify with unit tests of `run`: exit status 1 and the usage line for three arguments even when there is no settings file; exit status 1 for a cap of 25; exit status 0 for valid input; the manager and the worker return 1 with no arguments, with an error that names a missing key.
- [ ] 4.3 Verify the JARs by hand from the repository root, with a filled-in `config/app.properties` (non-secret values only): `java -jar local-app/target/local-app.jar` prints the usage line; `java -jar local-app/target/local-app.jar samples/input-example.txt out.html 2 5` logs the arguments and the settings with timestamps and exits 0; `java -jar manager/target/manager.jar` and `java -jar worker/target/worker.jar` with no arguments exit with a settings error, and with the arguments from `toArguments` exit 0. No log line comes from SLF4J about a missing provider.

## 5. Integration check before commit

- [ ] 5.1 Run `mvnw.cmd clean verify` from a clean clone of the branch. Verify: the build succeeds and all tests pass.
- [ ] 5.2 Scan the repository for AWS access key IDs (`AKIA`, `ASIA`), secret access keys and session tokens, including the new `pom.xml` files, `config/app.properties.example` and the test resources. Verify: nothing is found; if anything is found, stop and do not commit.

## Workflow follow-up

- Not implemented in this change, by design (D8): deleting a message that fails to decode from its queue, at every consumer. It is implemented and tested against real SQS in roadmap item 4 (`sqs-s3-plumbing`), which lists it.
- Summarize what was implemented and why, in terms the student can explain in the exam, with references to 0005, 0009, 0011 and 0012 (CLAUDE.md).
- Archive the change after the student has reviewed it.
