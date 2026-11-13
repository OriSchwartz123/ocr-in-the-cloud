# 0009 — Project structure and deployment

- Status: accepted

## Context

The run command uses one JAR (assignment p. 3), but the OCR dependencies belong in the "Worker pom.xml" (assignment p. 7). Credentials in code are forbidden (assignment p. 8). In the AWS Academy environment, IAM roles cannot be created. The assignment warns about region inconsistency (assignment p. 5).

### The source of the credentials in the code

- The decision above names the credentials file for the local application and `LabInstanceProfile` for the instances, and says that the SDK reads the file "automatically". The SDK's default chain also reads environment variables and Java system properties, before the file, and the instance profile after it. Raised as Q3 in the `sqs-s3-plumbing` proposal.

## Decision

- A multi-module Maven project: `common`, `local-app`, `manager`, `worker`. Each module produces its own JAR. The JAR of `local-app` is `yourjar.jar` from the run command. The OCR dependencies are only in the `pom.xml` of `worker`.
- The manager and worker JARs are in S3, and are downloaded on every startup of an instance via user-data.
- Machine image: creating one is allowed. Our own machine image with Java 17; the JARs are downloaded from S3 on every startup via user-data. `ocr-base-v1` was created in the experiment (`docs/experiments/aws-environment-test.md`); it also includes Tesseract from the repository, which is not needed with bytedeco (0010).
- user-data must start exactly with `#!/bin/bash`, and is base64-encoded when sent from the code.
- Operating system: Ubuntu 26.04 LTS, x86_64. This is the version that was tested.
- Permissions for the local application: the standard AWS credentials file on the computer, which the SDK reads automatically. It is updated from AWS Details every session.
- Permissions for the instances in the cloud: `LabInstanceProfile`.
- One region.
- The code is based on the patterns in the `code-examples` folder.
- AWS SDK for Java v2, version 2.57.0 only (ec2, s3, sqs). SDK v1 is not used anywhere. The patterns in `code-examples` remain relevant, since the v2 API has barely changed between these versions. If a pattern from there does not work in 2.57.0, stop and report it.
- Java 17 for all modules.

### The source of the credentials in the code

- Each component has exactly one source of credentials, set explicitly in the code when its AWS clients are created:
  - The local application: only the standard AWS credentials file, with the profile `default`, or the profile named by `AWS_PROFILE`.
  - The manager and the worker: only the instance profile, `LabInstanceProfile`.
- No component uses the SDK's default chain, or a chain of several sources. None reads credentials from environment variables or Java system properties.
- When the source of a component has no credentials, the first call to AWS fails with the SDK's error, and no other source is tried.
- The tests against AWS run on the developer's computer, so they use the source of the local application.

## Why

- Modules: resolves the tension in the assignment between one "yourjar.jar" in the run command (assignment p. 3) and "Worker pom.xml" (assignment p. 7); the heavy OCR dependencies stay with the worker.
- JARs from S3 on every startup: a code change does not require a new machine image.
- A machine image with Java: fast startup of a worker, with nothing to install on startup.
- `#!/bin/bash` at the very start: in the experiment, user-data with spaces before it did not run, and the only sign was `cloud-init status: error` (`docs/experiments/aws-environment-test.md`). Base64: the EC2 API expects user-data encoded this way, as in the pattern in `code-examples`.
- Ubuntu 26.04 LTS, x86_64: the environment in which Java 17, the machine image and the OCR experiment were tested. x86_64 matches the native libraries of the OCR (0010).
- Credentials file: no credentials in code, in messages or in the repo (assignment p. 8).
- `LabInstanceProfile`: roles cannot be created in the environment, and this is the pre-existing role that grants access to SQS and S3.
- One region: the assignment warns about region inconsistency.
- SDK v2 2.57.0 only: this is the version in the assignment. Two versions of the same library are confusing, and they contain classes with similar names. According to AWS, SDK v1 has reached end of support.
- Java 17: originally chosen because Tess4J 5.20.0 requires Java 17. Tess4J was rejected in 0010, so it is no longer the reason. The OCR library that was chosen, bytedeco 1.5.14, requires at least Java 8 (its JARs are compiled for Java 8). The decision stays, for these reasons:
  - 17 is an LTS version.
  - All modules use the same version, so the build stays simple.
  - Verified that it is available in Ubuntu 26.04 (OpenJDK 17.0.21 from the Ubuntu repository), and it is in the machine image `ocr-base-v1` (`docs/experiments/aws-environment-test.md`).
  - The JDK in the development environment compiles to it.

### The source of the credentials in the code

- A mistake in the setup is found at once, at the first call. With a chain, another source would be loaded silently, and the mistake would show later, or not at all.
- The code states the sources of this decision and no others, so the rule does not depend on what is set on a computer.

## Options considered and rejected

- One JAR for all roles: the manager and the local application would carry the OCR dependencies.
- No machine image of our own, with user-data installing everything on every startup: a slower startup of every instance.
- Two regions: close to the deactivation threshold of 20 instances, and complicates queues, machine images and keys.
- Using the SDK versions from `code-examples`: they are older, and include a dependency on SDK v1.
- Java 8, as in `code-examples`: requires an older Tess4J (5.19.0 is the last version compiled for Java 8).

### The source of the credentials in the code

- The SDK's default chain, as in `code-examples/`: no code, but keys in environment variables, if a computer has them, win over the file.
- A chain of exactly the two sources, the file and then the instance profile, for every component: one piece of code works on a computer and on EC2, but a component that finds the wrong source uses it silently.

## Consequences

- The credentials need to be updated every four hours.

### The source of the credentials in the code

- The code that creates the AWS clients takes the component's source as a parameter.
- With only the instance profile, the manager and the worker cannot run on a local computer against the real SQS and S3. The roadmap runs them locally in `worker-loop` and `manager-core`. How they are run locally is to be decided before `worker-loop` (`docs/open-questions.md`).
