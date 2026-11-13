# Proposal

## Why

No product code exists yet. Every later change in `docs/roadmap.md` needs a buildable multi-module project, shared message classes and a single way to load settings. This is the first change in the roadmap (item 1), and every other change depends on it.

## What Changes

- A multi-module Maven project at the repository root, with the modules `common`, `local-app`, `manager` and `worker` (0009). Java 17 for all modules, and the AWS SDK for Java v2 BOM 2.57.0 in the parent `pom.xml` (0009).
- The Maven Wrapper (`mvnw`, `mvnw.cmd`), so the project builds without installing Maven.
- One runnable JAR per component, built with `maven-shade-plugin` including `ServicesResourceTransformer` (0011): `local-app.jar` (`yourjar.jar` from the run command), `manager.jar` and `worker.jar`.
- In `common`: the classes of the five message types (new task, image task, OCR result, done, `terminate`) with the fields from 0005, and their JSON serialization with Jackson, with a type field in every message body (0005, 0011).
- In `common`: settings loading. The local application reads `config/app.properties`. The manager and the worker read the same keys as `key=value` command-line arguments, which will be passed to them in user-data (0011). Only non-secret values. The settings are validated when they are loaded, including the global instance cap (at most 19) and the region (`us-east-1` or `us-west-2` only).
- In `local-app`: an entry point that validates the command-line arguments `inputFileName outputFileName manager-clients-n worker-files-n [terminate]` and loads the settings. In `manager` and `worker`: entry points that load the settings from their arguments. In this change, the entry points make no call to AWS.
- An update of `config/app.properties.example` with the settings keys.
- Logging through SLF4J with `slf4j-simple`, and tests with JUnit 6 (0011).
- The rule for a message that fails to decode, stated in the `message-protocol` spec for every consumer: log it and delete it from the queue, so that it does not return again and again (0012). This change provides the decoding by expected type and the log line; the deletion from the queue is implemented with the other SQS code (roadmap item 4).

## Capabilities

### New Capabilities

- `message-protocol`: the message types exchanged between the components, their fields, and how each message is encoded to and decoded from a JSON message body.
- `system-settings`: the non-secret settings of the system, where each component reads them from, and how they are validated.
- `local-application`: the behavior of the local application. This change adds its command-line arguments and how they are validated; later changes add to the same capability.
- `build-and-packaging`: how the project is built and which runnable JARs it produces.

### Modified Capabilities

None. There are no existing specs.

## Decisions and open questions

- Implements: 0005 (message types, fields, JSON, UUID task ID, line number), 0009 (modules, Java 17, SDK version, one JAR per module), 0011 (Jackson, settings in user-data arguments, `slf4j-simple`, `maven-shade-plugin`, JUnit 6). Partly 0003: the global instance cap as a configurable value, and the per-manager worker cap derived from it. Partly 0012: the requirement, the decoding by expected type and the log line; the deletion is in roadmap item 4.
- Closes no item in `docs/open-questions.md`. Decisions 0011 and 0012 were recorded during this proposal, for choices that no decision covered.

## Out of scope

- Any call to AWS: creating the bucket or queues, sending and receiving messages, launching instances (roadmap items 4, 5, 8).
- The OCR dependencies and any OCR code in `worker` (roadmap item 2).
- Parsing the input file, the summary file and building the HTML (roadmap item 3).
- The settings for queue names, the queue URLs that the worker receives when it is launched, and building the user-data script itself. The key set is extended by the changes that need them (roadmap items 4, 8).
- Deleting a message that fails to decode from its queue: it needs SQS, and is implemented once, in the shared receive method of roadmap item 4, which every consumer uses (0012).

## Impact

- New: root `pom.xml`, four module folders, `mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`.
- Changed: `config/app.properties.example`.
- Documents: `docs/decisions/0011-build-and-runtime-libraries.md` and `docs/decisions/0012-undecodable-messages.md` (new); `docs/roadmap.md` and `docs/message-protocol.md` (updated with 0012).
- New dependencies: Jackson 2.23.0, SLF4J 2.0.20, JUnit 6.1.3 for tests (0011).
- No change to `code-examples/` or `spikes/`. No AWS resources are created.
