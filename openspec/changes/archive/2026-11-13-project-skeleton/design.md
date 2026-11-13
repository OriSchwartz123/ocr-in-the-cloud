# Design

## Context

The repository has documents, `code-examples/` and a spike, but no product code (see proposal.md, Why). Constraints that shape this design:

- 0009: multi-module Maven, one JAR per module, Java 17, AWS SDK v2 2.57.0 only.
- 0005: JSON message body with a type field, the fields of each message, UUID IDs, line numbers.
- 0011: Jackson, settings as `key=value` arguments in user-data with non-secret values only, `slf4j-simple`, `maven-shade-plugin` with `ServicesResourceTransformer`, JUnit 6.
- 0012: every consumer logs and deletes a message that fails to decode.
- 0003: a configurable global instance cap (at most 19), and a per-manager worker cap of the cap minus 3.
- The development computer has JDK 25 and no Maven. `.gitignore` ignores `*.jar`, `target/` and `config/app.properties`.
- `code-examples/aws-project/pom.xml` uses SDK 2.18.16, Java 8 and SDK v1 (`aws-java-sdk-s3`). Per 0009 none of these is taken from it; this conflict is already recorded in 0009 ("Options considered and rejected").

The requirements are in the four spec files of this change; this document does not restate them.

## Goals / Non-Goals

**Goals:**

- A build that every later change only adds to: new classes and new dependencies, without restructuring the modules or the `pom.xml` files.
- Message and settings classes that are immutable, validated on creation, and safe to share between threads.
- Every behavior in the specs is covered by a unit test that runs locally, with no AWS account. The one exception is the deletion from the queue in the requirement "Every consumer logs and deletes a message that fails to decode", which needs SQS; see D8 for what this change covers and where the rest is implemented.

**Non-Goals:**

- Adding the AWS SDK artifacts to the modules. Only the BOM is set in the parent now; each module gets `ec2`, `s3` or `sqs` in the change that first calls it (roadmap item 4). This keeps every dependency traced to the code that uses it.
- A general-purpose settings framework (environment variables, layered sources, defaults). There is one source per component, and every key is required.

## Decisions

### D1. Layout and coordinates

- The root `pom.xml` is both the aggregator (`<modules>`) and the parent of the four modules (`packaging` `pom`). Folders: `common/`, `local-app/`, `manager/`, `worker/`, each with `src/main/java` and `src/test/java`.
- `groupId` `dsp.ocr`, version `1.0-SNAPSHOT`. Java packages: `dsp.ocr.common`, `dsp.ocr.localapp`, `dsp.ocr.manager`, `dsp.ocr.worker`.
- `maven.compiler.release` 17 in the parent. `release`, not `source`/`target`: it also checks that only the Java 17 API is used, which matters because the JDK here is 25.
- `project.build.sourceEncoding` UTF-8.

Alternatives: a separate `parent/` module next to an aggregator — two `pom.xml` files to explain for no gain at this size; placing the product in a subfolder such as `app/` — the run commands and the wrapper become longer, and the spike already lives in its own folder, so there is no conflict at the root.

### D2. Dependency management in the parent

- `dependencyManagement` imports three BOMs: `software.amazon.awssdk:bom` 2.57.0 (0009), `com.fasterxml.jackson:jackson-bom` 2.23.0 (0011), `org.junit:junit-bom` 6.1.3. SLF4J has no BOM in use here; its version 2.0.20 is set once as a property and in `dependencyManagement`.
- `common`: `jackson-databind`, `slf4j-api`.
- `local-app`, `manager`, `worker`: `common`, and `slf4j-simple` with scope `runtime`. The provider is chosen by the runnable modules only, and not by the library `common`, so that a library never forces a logging implementation.
- All modules: `junit-jupiter` with scope `test`.
- Plugin versions are pinned in `pluginManagement`: `maven-compiler-plugin` 3.16.0, `maven-surefire-plugin` 3.6.1, `maven-shade-plugin` 3.6.2. Without pinning, the version depends on the Maven version, and builds are not repeatable.

Alternatives: versions written in each module — the same version in several places, which 0009 rejects for the SDK ("two versions of the same library are confusing"); adding the SDK artifacts now — dependencies with no code that uses them. The choice of the libraries themselves, including JUnit 6 over JUnit 5, is in 0011.

### D3. Maven Wrapper, script-only

- Maven Wrapper 3.3.4 of type `only-script`: the files are `mvnw`, `mvnw.cmd` and `.mvn/wrapper/maven-wrapper.properties`. There is no `maven-wrapper.jar`; the scripts download Maven themselves (with PowerShell on Windows and with `curl` or `wget` on Linux).
- `maven-wrapper.properties` sets `distributionUrl` to Apache Maven 3.9.16 on Maven Central, and `distributionSha256Sum` to its SHA-256, so a corrupted or replaced download fails.
- Since Maven is not installed, the files are taken from the `maven-wrapper-distribution` 3.3.4 artifact (`only-script` classifier) on Maven Central, not generated with `mvn wrapper:wrapper`.
- `.gitattributes`: `mvnw` with `eol=lf` (a CRLF in a shell script breaks it on Linux), and `*.cmd` with `eol=crlf`.

Alternatives: the default wrapper type with `maven-wrapper.jar` — a binary file in the repository, and `.gitignore` excludes `*.jar`, so an exception would be needed; installing Maven — every machine needs it, which this change is meant to avoid; Maven 4 (release candidate only) — not a final release; Maven 3.10.0 — newer, but 3.9.x is the long-used line and nothing here needs 3.10.

### D4. Runnable JARs with `maven-shade-plugin`

- The parent defines the plugin in `pluginManagement`, bound to `package`, with:
  - `ServicesResourceTransformer`, so `META-INF/services` files with the same name are merged (0011).
  - A filter that excludes `META-INF/*.SF`, `META-INF/*.DSA` and `META-INF/*.RSA` from all artifacts.
  - `createDependencyReducedPom` false, so no extra `pom.xml` is written into the module folder.
- `local-app`, `manager` and `worker` activate the plugin and add `ManifestResourceTransformer` with their main class. Each sets `finalName` to its artifact ID, so the outputs are `local-app/target/local-app.jar`, `manager/target/manager.jar` and `worker/target/worker.jar`.
- `common` is not shaded; it is a library used by the other three.

This is the configuration that worked in the spike (`spikes/ocr-comparison/pom.xml`), without its `dist/` folder: here each JAR stays in its module's `target/`, which is already git-ignored.

Alternatives: in 0011.

### D5. Messages: a sealed interface of records, with a Jackson type field

- `Message` is a sealed interface; the five types are records that implement it: `NewTask`, `ImageTask`, `OcrResult`, `Done`, `Terminate`. A record is immutable and has `equals` by value, which the specs use (round trip, two image tasks with the same link are different).
- `S3Location` is a record of `bucket` and `key`.
- The type field: `@JsonTypeInfo(use = NAME, property = "type")` on `Message` and `@JsonSubTypes` with one name per record. Jackson writes the name on encoding, and on decoding creates the record that the name maps to.
- Validation is in the compact constructor of each record (non-null and non-empty strings, line number at least 1, n values at least 1, the OCR result is success with a text location or error with a description, never both). Jackson creates a record through its canonical constructor, so a decoded message goes through the same validation as one created in code. A violation throws `MessageFormatException`.
- `OcrResult` has two factory methods, `success(...)` and `error(...)`, so code cannot build the invalid combinations by mistake. The field that does not apply is null and is not written (`@JsonInclude(NON_NULL)`).
- `MessageCodec` has `encode(Message)`, `decode(String)`, `decode(String, Class<T>)` for a queue that carries one type, and `decodeOneOf(String, Class<?>...)` for the shared input queue, which carries both new task and `terminate` messages. It holds one `ObjectMapper`, configured once with:
  - `FAIL_ON_UNKNOWN_PROPERTIES` on (the Jackson default, kept on purpose): a body with a field we do not define, such as `text`, fails. All components come from one build, so a field is added to all of them together.
  - `FAIL_ON_NULL_FOR_PRIMITIVES` on, `ACCEPT_FLOAT_AS_INT` and scalar coercion off, and `FAIL_ON_TRAILING_TOKENS` on. A missing number (`lineNumber`, `workerFilesN`, `managerClientsN`, `success`) fails as missing and does not silently become 0, through `@JsonProperty(required = true)` on those record components; a missing object field arrives as null and fails the null check of the record's constructor. (`FAIL_ON_MISSING_CREATOR_PROPERTIES` was not used: it would also reject the OCR result's two optional fields when they are absent.)
  - Every Jackson exception, and every validation error, reaches the caller as `MessageFormatException`, with the expected type and the type found when they differ.
- `MessageFormatException` is unchecked. A record's canonical constructor cannot declare a checked exception, and one exception type for creation and for decoding keeps receivers simple: there is exactly one exception to catch where a message is received, and what happens then is D8.
- The task ID and the client ID are `java.util.UUID`; Jackson writes them as the standard string and rejects a string that is not a UUID.
- Wire names (the JSON that is visible in the SQS console):
  - Type values: `new-task`, `image-task`, `ocr-result`, `done`, `terminate`.
  - New task: `taskId`, `inputFile` (`{bucket, key}`), `responseQueueUrl`, `workerFilesN`, `managerClientsN`.
  - Image task: `taskId`, `lineNumber`, `link`.
  - OCR result: `taskId`, `lineNumber`, `link`, `success`, and `textLocation` (`{bucket, key}`) or `errorDescription`.
  - Done: `taskId`, `summaryFile` (`{bucket, key}`).
  - `terminate`: `clientId`.
  These names are added to `docs/message-protocol.md`.

Alternatives:
- One class with a type enum and all fields nullable: no compile-time check of which fields belong to which type.
- Dispatch by hand (read `type` with a tree, then map to the class): what Jackson's type field already does; more code to explain.
- A type of S3 location as one string `s3://bucket/key`: needs parsing in every receiver; two fields need none.
- Ignoring unknown fields (tolerant reader): fits systems with independent versions; here it would hide a mistake, such as a worker that puts extracted text into a message against 0006.
- A checked exception: not possible from a record's canonical constructor, as above.

### D6. Settings: one record, two sources, one validation

- `Settings` is a record of the six settings in the `system-settings` spec, with `perManagerWorkerCap()` returning the global instance cap minus 3 (0003). The cap is stored as an `int`; the rest are strings.
- `SettingsLoader` has:
  - `fromFile(Path)`: reads a properties file in UTF-8 with `java.util.Properties`. A missing file gives the error that says to copy the example.
  - `fromArguments(String[])`: each argument split at the first `=`. No `=`, or the same key twice, is an error.
  - Both build a `Map<String, String>` and pass it to one validation method, so the file and the arguments are validated by the same code.
  - `toArguments(Settings)`: the six `key=value` strings, in a fixed order, for the user-data command line (0011). The user-data itself is built in roadmap item 8.
- Validation order: unknown keys, missing keys, then each value (the safe character set, the region, the cap range 4–19). The error names the key. An error about an unknown key never includes its value, so that a credential pasted by mistake is not printed.
- `SettingsException` is unchecked, for the same reason as D5 (validation in the record's constructor).
- The local application uses `config/app.properties` relative to its working directory: the run commands start at the repository root. `config/app.properties.example` is updated to the six keys with empty values, which fail validation until they are filled in.

Alternatives:
- Reading environment variables or system properties as well: a second source, and the question of which wins; not needed.
- Defaults for missing keys: a wrong default, such as a cap of 19 in an account limited to 9, is worse than a clear error.
- Quoting values in the user-data instead of restricting their characters: every valid value (region, bucket name, machine image ID, instance type, number) already fits the safe set, and quoting rules in bash are an easy place for a mistake.
- Allowing a cap of 1–3: the per-manager worker cap would be 0 or negative, and a manager could never launch a worker.

### D7. Entry points

- `dsp.ocr.localapp.LocalApplication`, `dsp.ocr.manager.Manager`, `dsp.ocr.worker.Worker`, each with `main`.
- Each `main` calls `run(String[] args)`, which returns an exit status, and then calls `System.exit` with it. Tests call `run` directly, without ending the test process.
- The local application: parses its arguments into a `LocalAppArguments` record (the `local-application` spec), then loads the settings from the file, logs the arguments and the settings, and returns 0. The manager and the worker: load the settings from their arguments, log them, and return 0. In this change nothing else happens; the later changes add the work after these steps.
- Exit status 0 on success and 1 on any argument or settings error. The error is printed on stderr; for argument errors the usage line is printed too.
- `slf4j-simple` is configured in `simplelogger.properties` in each runnable module: date and time on every line, and the thread name. The thread name matters once the manager and the worker have several threads.

Alternatives: one shared `main` with a role argument — contradicts one JAR per role (0009); a command-line library such as picocli — a dependency for five positional arguments.

### D8. Messages that fail to decode (0012)

The requirement is in the `message-protocol` spec; the decision and its reasons are in 0012. It is split between two changes, because deleting a message needs SQS and this change makes no call to AWS:

- This change, in `common`:
  - `MessageCodec.decode(String, Class<T>)` and `decodeOneOf(...)` throw `MessageFormatException` also for a valid message of a type the queue does not carry, so a consumer has one case to handle and not two.
  - `DecodeFailure.logLine(queueName, sqsMessageId, exception, body)` builds the log line of 0012: the queue, the SQS message ID, the decoding error, and the body cut to its first 500 characters. It is a pure function, so the content of the line and the cut are unit-tested here.
- Roadmap item 4 (`sqs-s3-plumbing`): the one shared receive method that every consumer uses. When decoding throws `MessageFormatException`, it logs the line from `DecodeFailure` at error level, deletes the message, and moves on to the next message, before any check of the receive count (0007). It is tested there against real SQS: a message with the body `hello` is deleted on its first receive and not received again. Since all four consumers (roadmap items 5, 6 and the client) receive through this method, none of them can skip the rule.
- The roadmap is updated accordingly: item 4 lists the shared handling of messages that fail to decode.

Alternatives: each consumer writes its own handling — four copies of the same rule, and one of them will drift; deleting inside `MessageCodec` — the codec would have to know about SQS, and it could no longer be tested without AWS.

### Failure cases

- Node dies, node stalls, broken communication: this change adds no communication and no threads. What it provides for those cases later:
  - A message received twice decodes to an equal record, which lets the manager record a duplicate OCR result on the same line (0005, 0007).
  - A malformed message body always fails with `MessageFormatException` and never yields a half-built message. Every consumer then logs it and deletes it, so it does not return to the queue again and again (0012, D8).
  - The cost of deleting: if the deleted message belonged to a task — an image task, an OCR result or a done message — that task never finishes, and its client waits, since the client has no fixed timeout (0008). With one build, this happens only through a bug or through components of different versions (see Risks); the log line, with the body, is how it is found.
- Invalid settings stop a component before any call to AWS. In particular, a cap above 19 can never reach the code that launches instances. This is the first guard; the count of running instances before every launch (0003) is the second.
- A manager or worker on EC2 that exits on a settings error leaves its instance running. Roadmap item 8 must make the user-data script shut the instance down when the `java` process exits; with shutdown from inside set to terminate (0008), the instance is then terminated. Recorded here so it is not missed.

### Scalability and threads

- No thread is started in this change.
- `MessageCodec` holds one `ObjectMapper` that is configured once and then only used; Jackson documents this use as thread-safe. The manager's threads (open question "Which threads, and what is the role of each one?") can share it without locking.
- `Settings` and all messages are immutable records, so they can be shared between threads without copying.
- The size of every message does not depend on the size of the input file or of the extracted text, since texts are never in a message (0006). The largest field is a link or a queue URL.
- UUIDs need no coordination between clients, so the number of clients does not matter (0005).

## Risks / Trade-offs

- [The shade plugin warns about overlapping resources, such as `module-info.class` and license files from several JARs] → harmless for a JAR run with `java -jar` (the module path is not used); the warnings stay, and are explained instead of hidden.
- [JUnit 6 is newer than most examples (0011)] → the tests use only the basic Jupiter API (`@Test`, assertions), which is the same in JUnit 5.
- [The wrapper downloads Maven from the internet on first use] → the download is verified by SHA-256; after the first run it is cached in `~/.m2/wrapper`.
- [Components of different versions running at the same time. The JARs are downloaded from S3 on every instance startup (0009), so uploading new JARs does not change instances that are already running: a manager from the old version keeps running, and the workers it launches after the upload download the new worker JAR. Messages left in the shared input queue by an old client have the same effect. Since unknown fields are rejected, every message between such components fails to decode, is logged and deleted (0012), and their tasks never finish] → run the cleanup script between versions, before uploading new JARs: it terminates all the system's instances and deletes the system's queues (0008), so after it only the new version runs, and no old message is left. This procedure is part of roadmap item 10, and is written in the README.
- [Settings in user-data are visible to anyone with access to the instance] → only non-secret values are accepted, and the unknown-key rule rejects any credential key (0011).

## Migration Plan

Nothing to migrate: no product code exists. To roll back, delete the four modules, the root `pom.xml` and the wrapper files.
