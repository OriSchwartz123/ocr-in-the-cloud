# 0011 — Build and runtime libraries

- Status: accepted

## Context

0005 decides that the message body is JSON, and that this means a dependency on a JSON library, without choosing one. 0009 decides on a multi-module Maven project in which each module produces its own JAR, and the run command is `java -jar yourjar.jar ...` (assignment p. 3), so every JAR must be runnable on its own. The manager and the worker run on EC2 and need non-secret settings (region, bucket, machine image, instance types, global instance cap) that the local application has in `config/app.properties`. AWS SDK for Java v2 writes its logs through SLF4J, and without an SLF4J provider it prints a warning on every run. AWS SDK v2 registers some of its components in `META-INF/services` files, and several of its JARs contain a file with the same name. Each component must be testable locally before it is tested on AWS (assignment p. 5), so a test framework is needed.

### The worker's queue URL arguments

- 0001 says that the URL of the results queue is passed to the worker when it is launched, and the architecture says the same of the worker queue. The names of the arguments were not decided. Raised as Q1 in the `worker-loop` proposal.

## Decision

- JSON library: Jackson (`jackson-databind`), 2.x line, version 2.23.0 through `jackson-bom`. The message type field is mapped to the message class with `@JsonTypeInfo` and `@JsonSubTypes`.
- Settings of the manager and the worker: passed as command-line arguments of the `java -jar` command in user-data. The local application reads `config/app.properties` and passes the values to the manager when it launches it; the manager passes them on to its workers in the same way. The arguments contain only non-secret values. No credentials, keys or session tokens are ever passed in user-data; the instances get their permissions from `LabInstanceProfile` (0009).
- Logging: SLF4J (`slf4j-api`) with `slf4j-simple`, version 2.0.20, which prints to stderr.
- Packaging: `maven-shade-plugin`, version 3.6.2, builds one runnable JAR per module with all its dependencies, with `Main-Class` in the manifest. The configuration must include `ServicesResourceTransformer`, so that the `META-INF/services` files of the SDK JARs are merged and do not overwrite each other. Signature files of signed dependencies (`META-INF/*.SF`, `*.DSA`, `*.RSA`) are excluded.
- Tests: JUnit 6 (JUnit Jupiter), version 6.1.3 through `junit-bom`, run by `maven-surefire-plugin`. Test scope only; it is not inside any runnable JAR.

### The worker's queue URL arguments

- The worker takes two more arguments that only it knows, like `ocr.tessdata` (0014): `queue.worker=<URL>` and `queue.results=<URL>`, the queue URLs of its manager's worker queue and results queue.
- Both are required, and each appears at most once. Their values follow the character rule of the shared settings: letters, digits and `.`, `_`, `:`, `/`, `-`. The rule must keep `_`, because SQS allows it in a queue name, so it can appear in a queue URL.
- They are not shared settings, and not keys of `config/app.properties`. The manager passes them when it launches a worker; the worker's command line is built in `ec2-deployment` (0014).

## Why

- Jackson: the standard JSON library for Java; it supports Java records and a type field that maps directly to the right class, so reading a message returns the right message class without hand-written dispatch. The 2.x line: most documentation and examples use its API; the AWS SDK shades its own copy, so there is no conflict with it.
- Command-line arguments in user-data: one source of the settings, the local application's file; no additional file to upload to S3 and keep in sync; the manager does not need to know a bucket name before it can read its settings. The user-data limit is 16 KB, far more than needed. user-data can be read by anyone with access to the instance, which is why only non-secret values go there; this matches the rule against credentials in messages and code (assignment p. 8).
- `slf4j-simple`: the same as in `code-examples`; one dependency with no configuration file; the SDK's own logs become visible too, which helps debugging. On EC2, the output is written to a file by the user-data command.
- `maven-shade-plugin`: one file per component to upload to S3 and run with `java -jar`; it was already used in the OCR experiment and worked on Windows and on Linux (`docs/experiments/ocr-comparison.md`). `ServicesResourceTransformer`: without it, one `META-INF/services` file overwrites another with the same name, and the SDK can fail at runtime because it does not find a component. Signature files: they are invalid inside a merged JAR, and Java refuses to load it.
- JUnit 6: the current release of the standard Java test framework; it requires Java 17, which all modules use (0009). The tests use only its basic API (`@Test`, assertions, temporary folders), which is the same as in JUnit 5, so the examples written for JUnit 5 still apply.

### The worker's queue URL arguments

- No call to SQS is needed to find the queues, and the worker gets every input the same way, as `key=value` arguments.
- The worker does not depend on queue names, which `manager-core` sets (0001).

## Options considered and rejected

- Gson: smaller (about 300 KB against about 2 MB), but has no built-in support for polymorphic types — the type field would need to be read first and dispatched by hand — and its support for records is partial.
- org.json: every field of every message is mapped by hand; a lot of repeated code, and no type checking.
- Jackson 3.x (`tools.jackson`): the newer major version, with renamed packages; less documentation and fewer examples, and it gives nothing this project needs.
- A settings file inside each JAR: every change of a value requires a new build and a new upload to S3.
- A settings file in S3, downloaded by user-data together with the JAR: another file to upload and keep in sync, and the bucket name must still be known in advance.
- `System.out` only: the SLF4J warning on every run, and the SDK's logs are not shown.
- Logback: more flexible (files, rotation, a level per package), but needs `logback.xml` and more to explain.
- `maven-assembly-plugin` (`jar-with-dependencies`): does the same, but does not merge `META-INF/services` files, which can break the SDK.
- A thin JAR with a `lib` folder: many files to upload to S3 and download on every startup, and it does not match one `yourjar.jar` file in the run command.
- JUnit 5: works on Java 17 as well, and has more examples, but it is the previous major version; for the basic API used here the two are the same, so there is no reason to start a new project on the older one.

### The worker's queue URL arguments

- One argument with an ID of the manager, from which the worker builds the two names and looks their URLs up: one argument instead of two, but the worker would depend on names that are not decided yet, and would make two more calls at startup.

## Consequences

- Each JAR carries Jackson and SLF4J (about 2 MB).
- The user-data of the manager and of the worker is built from the settings, so a mistake in a value shows up only when the instance starts up. The settings are validated when they are loaded, in the local application and again in each component.
- The local application's settings file is the only place where values are changed; the manager and the worker do not read any file of settings.

### The worker's queue URL arguments

- The worker's command line has two more arguments, different for the workers of each manager.
