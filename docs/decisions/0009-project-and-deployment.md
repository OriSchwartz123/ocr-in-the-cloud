# 0009 — Project structure and deployment

- Status: accepted

## Context

The run command uses one JAR (assignment p. 3), but the OCR dependencies belong in the "Worker pom.xml" (assignment p. 7). Credentials in code are forbidden (assignment p. 8). In the AWS Academy environment, IAM roles cannot be created. The assignment warns about region inconsistency (assignment p. 5).

### The source of the credentials in the code

- The decision above names the credentials file for the local application and `LabInstanceProfile` for the instances, and says that the SDK reads the file "automatically". The SDK's default chain also reads environment variables and Java system properties, before the file, and the instance profile after it. Raised as Q3 in the `sqs-s3-plumbing` proposal.
- With only the instance profile, the manager and the worker could not run on a local computer against the real SQS and S3, while the assignment recommends running every component locally before the cloud (assignment p. 5), and the roadmap does so in `worker-loop` and `manager-core`. Raised as an open question after Q3.

### No credentials at the client's startup

- The decision above says that a component whose source has no credentials fails at once with a clear message that names the source. The SDK reports missing credentials only at the first call, with its own message, and 0020 would then try to send `terminate`, which fails in the same way. Raised as Q2 in the `client-aws-wiring` proposal.

### No credentials at the worker's startup

- "No credentials at the client's startup" left to the worker's own change whether it checks the same way. A check of the credentials file alone would not catch a local run that forgot `credentials=profile`, or an instance launched without `LabInstanceProfile`. Raised as Q3 in the `worker-loop` proposal.

### No credentials at the manager's startup

- "No credentials at the client's startup" left to the manager's own change whether it checks the same way. Raised as Q5.2 in the `manager-core` proposal.

### The SDK artifact `imds`

- The decision above lists the SDK artifacts ec2, s3 and sqs. The manager's instance ID comes from the instance metadata service (0022, "The source of the launch time on EC2"), which the SDK reaches through the artifact `imds`. Raised as Q1 in the `ec2-deployment` proposal.

### The EC2 client

- The client and the manager call EC2 from `ec2-deployment` on. Raised in Q18 of the `ec2-deployment` proposal.

### Uploading the JARs

- The decision above downloads the JARs from S3 on every startup, and 0012 uploads new JARs between versions, but who uploads them was not decided. There is no AWS CLI on the student's computer. Raised as Q8 in the `ec2-deployment` proposal.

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
  - The manager and the worker: the source named by their startup argument `credentials`, which has two values:
    - `credentials=instance`: only the instance profile, `LabInstanceProfile`. This is the default. user-data does not pass the argument, so in the cloud the source is always `LabInstanceProfile`.
    - `credentials=profile`: only the standard AWS credentials file, as for the local application. Used only when the manager or the worker is run on a local computer.
  - The local application does not take the argument; its source is always the credentials file.
- No component uses the SDK's default chain, or a chain of several sources. None reads credentials from environment variables or Java system properties.
- When the chosen source of a component has no credentials, the component fails at once with a clear message that names the source, and no other source is tried.
- The tests against AWS run on the developer's computer, so they use the source of the local application.

### No credentials at the client's startup

- After its arguments and settings were checked, and before its first call to AWS, the client asks its credentials provider (the credentials file, with the profile `default` or the one named by `AWS_PROFILE`) for its credentials once.
- If there are none (no credentials file, or no such profile in it), the client prints that no credentials were found in the credentials file, names the profile, says that they are copied from AWS Details, and exits with status 1. It makes no call to AWS, so it creates nothing, and it does not try to send `terminate`.
- The check does not prove that the credentials are valid: credentials that have expired pass it, and are found at the first call (0020).

### No credentials at the worker's startup

- After its arguments and `eng.traineddata` were checked, and before its OCR engines are initialized, the worker asks its one source of credentials for its credentials once, whichever source it is: the credentials file with `credentials=profile`, or the instance profile with `credentials=instance` or no argument.
- If there are none, it prints an error that names the source (and, for the file, the profile), makes no call to SQS or S3, and exits with a non-zero status.
- As for the client, the check does not prove that the credentials are valid.

### No credentials at the manager's startup

- As the worker: after its arguments were checked, and before its first call to AWS, the manager asks its one source of credentials for its credentials once, with the same shared code. If there are none, it prints an error that names the source (and, for the file, the profile), makes no call to AWS, and exits with status 1.

### The SDK artifact `imds`

- The manager uses the SDK artifact `imds`, of the same SDK, with the version 2.57.0 from the same BOM, in addition to ec2, s3 and sqs.

### The EC2 client

- The EC2 client is created as the SQS and S3 clients are: the region of the settings, the component's one source of credentials, and `RetryMode.STANDARD` (0020).

### Uploading the JARs

- Before it launches a manager, the client looks for `manager.jar` and `worker.jar` in the folder of its own JAR, and uploads each to the `jars` folder of the bucket if it is missing there or differs from the local file.
- The build copies the three JARs to the folder `dist/` at the root of the repository, which git ignores, and the client is run from there (`java -jar dist/local-app.jar …`), so the folder of its own JAR is `dist/`.
- "Differs": the size and the MD5 of the local file against the size and the ETag of the object; an object uploaded in one part has the MD5 of its content as its ETag.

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

### JARs from S3 or inside the machine image

The assignment (p. 5) suggests an image that also holds the JARs, and downloading them in user-data only if an image cannot be created. We download them although an image is possible.

- A code change does not need a new image: building an image takes minutes and its ID must be updated in the settings.
- No risk of a different version: the manager, the workers and the client all use the JARs that the client uploaded to S3, so they cannot run with a version different from the client's. With JARs in the image, an image that is not rebuilt after a code change would run old code.
- The price: a download on every start, inside the 23 to 28 seconds measured from the launch until the process was up.
- To move the JARs into the image: copy them to `/opt/dsp-ocr` while building the image, and remove the download from user-data (0024).

### The source of the credentials in the code

- A mistake in the setup is found at once, at the first call. With a chain, another source would be loaded silently, and the mistake would show later, or not at all.
- The code states the sources of this decision and no others, so the rule does not depend on what is set on a computer.
- The `credentials` argument: a local computer has no `LabInstanceProfile`, and the assignment recommends running every component locally before the cloud (assignment p. 5). Choosing the source explicitly keeps the principle above: a mistake in the setup is found at once, and is not loaded silently from another source.
- `instance` as the default, not passed by user-data: the cloud needs nothing extra, and nothing in user-data can select the file by mistake.

### No credentials at the client's startup

- The message names the source and says what to do, as the decision above requires, and it comes before anything is created.
- No call can succeed without credentials, so trying to send `terminate` would only add a second error message.
- The check is part of preparing the AWS clients, so the rule of 0020 that sends `terminate` after any failure, which applies "once the client has its AWS clients", does not apply yet.

### No credentials at the worker's startup

- A mistake in the setup is found in seconds, before the slowest step, loading the engines, with a message that names the source.
- On EC2 the log of a worker is harder to reach than a terminal, so one clear line at startup is worth more there.

### No credentials at the manager's startup

- The same rule and the same code as the worker, for the same reasons.

### The SDK artifact `imds`

- It is part of the same SDK, in the same version, so the rule "SDK v2 2.57.0 only" above still holds.

### The EC2 client

- One rule for every AWS client of a component (0020).

### Uploading the JARs

- No manual step to remember, and no AWS CLI needed: the client already has an S3 client. Uploading only what is missing or different keeps a normal run to a few calls.
- `dist/`: one folder with the three files that a run needs, the same for the student and for the examiner; the folder of the client's own JAR works from any working directory.
- Size and ETag: one `HeadObject` per JAR, with no download.

## Options considered and rejected

- One JAR for all roles: the manager and the local application would carry the OCR dependencies.
- No machine image of our own, with user-data installing everything on every startup: a slower startup of every instance.
- The JARs inside the machine image: no download on every start, but a new image for every code change, and a risk of a version that differs from the client's.
- Two regions: close to the deactivation threshold of 20 instances, and complicates queues, machine images and keys.
- Using the SDK versions from `code-examples`: they are older, and include a dependency on SDK v1.
- Java 8, as in `code-examples`: requires an older Tess4J (5.19.0 is the last version compiled for Java 8).

### The source of the credentials in the code

- The SDK's default chain, as in `code-examples/`: no code, but keys in environment variables, if a computer has them, win over the file.
- A chain of exactly the two sources, the file and then the instance profile, for every component: one piece of code works on a computer and on EC2, but a component that finds the wrong source uses it silently.
- Testing the manager and the worker locally only with fakes, and against AWS only on EC2: a fake does not behave exactly like the real SQS and S3, so a real problem would be found only on EC2, where every attempt is slower and costs money.

### No credentials at the client's startup

- No check of our own: the first step fails with the SDK's error, and the client then tries to send `terminate`, which fails with the same error.
- Recognizing the SDK's exception by its message, at any step: matching the text of an error was rejected for expired credentials (`sqs-s3-plumbing`, design D7).

### No credentials at the worker's startup

- Checking only the credentials file, as the client does: a local run without `credentials=profile` would fail only at the first receive, with the SDK's error.
- No check: the first receive fails with the SDK's error.

### No credentials at the manager's startup

- No check: a setup mistake shows as an SDK error while the queues are created.

### The SDK artifact `imds`

- `curl` in user-data, with the ID passed as a manager argument: no new artifact, but more bash in user-data and one more argument.

### Uploading the JARs

- A separate entry point in `local-app`, run by hand after each build: one more step that must be remembered.
- The two JARs inside the `local-app` JAR: one file to hand over, but a larger JAR and a more complex build.
- Copying the JARs by hand next to `local-app.jar`: a step to remember after every build.
- A fixed `dist/` relative to the working directory: fails when the client is run from another folder.
- Uploading on every run: about 30 MB on every run.

## Consequences

- The credentials need to be updated every four hours.

### The source of the credentials in the code

- The code that creates the AWS clients takes the component's source as a parameter.
- The manager and the worker have one more startup argument, `credentials`, beside the settings (0011). Like the worker's `ocr.tessdata` (0014), it is not one of the shared settings and not a key of `config/app.properties`. It is added to their argument parsing in `worker-loop` and `manager-core`, together with the requirement of the `system-settings` spec that every other argument is loaded as a setting.
- The user-data command line does not change (0011).

### No credentials at the client's startup

- One more call in the code that creates the AWS clients. Whether the manager and the worker check the same way is decided in their own changes.

### No credentials at the worker's startup

- With `credentials=instance` on a computer that is not EC2, the check waits a few seconds for the instance metadata service before it fails.
- The shared code that checks credentials handles both sources.

### No credentials at the manager's startup

- With `credentials=instance` on a computer that is not EC2, the check waits a few seconds before it fails, as for the worker.

### The SDK artifact `imds`

- `openspec/config.yaml` lists `imds` with the other SDK artifacts, with a reference to this subheading.

### The EC2 client

- The code that creates the AWS clients has a third kind of client.

### Uploading the JARs

- The run command of the client is `java -jar dist/local-app.jar …`, and the build's `dist/` must hold all three JARs.
- A client run with new JARs uploads them, and the instances launched after that run the new versions. The rule of 0012 still holds: the cleanup script runs between versions, so that components of different versions never run together.
