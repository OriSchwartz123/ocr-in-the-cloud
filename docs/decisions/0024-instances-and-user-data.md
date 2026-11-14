# 0024 — Instances, the machine image and user-data

- Status: accepted

## Context

0009 decides our own machine image with Java 17, `LabInstanceProfile`, and user-data that starts exactly with `#!/bin/bash` and downloads the JARs from S3 on every startup; 0008 decides that a shutdown from inside terminates an instance; 0011 decides that the output of a component is written to a file by the user-data command. They do not decide the details of a launch, what is in the machine image, how user-data downloads a JAR, or what it does after the process exits.

### Downloading the JAR

- Instances have `LabInstanceProfile`, and S3 access with the AWS CLI on an instance was verified (`docs/experiments/aws-environment-test.md`). A presigned URL in user-data would carry a session token (`X-Amz-Security-Token`), a credential in user-data, against 0011. Raised as Q9 in the `ec2-deployment` proposal.

### The machine image

- `ocr-base-v1` was made for the experiment: Java 17, and Tesseract 5.5.0 from the repository, which bytedeco does not need (0010). Whether it has the AWS CLI was not checked. `eng.traineddata` is in the machine image (0014, "The source and version of `eng.traineddata` in the cloud"). Raised as Q10 in the `ec2-deployment` proposal.

### The CPU credit mode

- In the default unlimited mode, a t3 instance may use the CPU above its baseline, at an extra cost; OCR loads the CPU for a long time. Standard mode can be set when a t3 instance is launched (`docs/experiments/aws-environment-test.md`). The instance type of the worker is chosen after the measurement of `ec2-deployment`. Raised as Q12 in the `ec2-deployment` proposal.

### What user-data does after the process exits

- The worker exits with status 1 on a failure that will not change (0021). The manager exits with status 0 after a shutdown on `terminate`, and with status 1 after a failure (0022). Until `scaling-and-lifecycle`, nothing else terminates their instances. Raised as Q14 in the `ec2-deployment` proposal; 0021 left it to `ec2-deployment`.

### The logs

- The output of a process on EC2 is in a file on the instance (0011). The measurement of `ec2-deployment` needs the time of each image, and the worker logs no line for an image that succeeded (P3 of `local-integration`). Raised as Q13 and Q14 in the `ec2-deployment` proposal.

### Details of a launch

- The folders on the instance, the keys of the JARs, a key pair and inbound rules. Raised as Q18 in the `ec2-deployment` proposal.

## Decision

### Downloading the JAR

- user-data downloads the JAR with `aws s3 cp` of the AWS CLI in the machine image, with the credentials of the instance profile.

### The machine image

- A new machine image, `ocr-base-v2`, from Ubuntu 26.04 LTS x86_64 (0009): Java 17, the AWS CLI, `eng.traineddata` of `tessdata` in `/opt/tessdata` (0014), and the package `time` (for `/usr/bin/time -v` in the measurement).
- It is built by hand in the console, from one instance, and every step is recorded in `docs/experiments/ocr-base-v2.md`, so that it can be built again.

### The CPU credit mode

- Every t3 instance of the system, a manager or a worker, is launched in standard mode.
- The instance type of the worker is chosen after the measurement of `ec2-deployment`.

### What user-data does after the process exits

- After the process exits, with any status, user-data uploads the process's log to S3 and then runs `shutdown -h now`, which terminates the instance (0008). The same for a manager and a worker.
- The key of the log is `logs/<role>-<instance ID>.log`; user-data reads the instance ID from the metadata service with `curl` (an IMDSv2 token, then the ID).
- If the upload fails, user-data shuts the instance down anyway.

### The logs

- The output of the process is written to `/var/log/dsp-ocr/<role>.log`, where the role is `manager` or `worker`.
- The worker logs one info line per image, with the task ID, the line number, the outcome (success, permanent error or transient error), and the time in milliseconds of the download and of the OCR.

### Details of a launch

- The JARs are downloaded to `/opt/dsp-ocr/`, from the keys `jars/manager.jar` and `jars/worker.jar` of the bucket of the settings.
- No key pair, and no inbound rule, on any instance of the system.

## Why

### Downloading the JAR

- One command, with the instance profile, and no code of our own on the instance.

### The machine image

- Only what the system needs: Tesseract from the repository is not used (0010), and a new image is not built on what an experiment left. Recorded steps make it explainable and repeatable.
- By hand: it is built once, so a script would be one more program for a one-time step.
- `time`: its `-v` prints the peak memory of the process when it exits, with nothing else running on the instance.

### The CPU credit mode

- A worker that runs OCR for a long time would otherwise use credits above the baseline and spend the budget; with standard mode it slows down instead. The manager too, so that no instance of the system can spend above its baseline.

### What user-data does after the process exits

- No idle paid instance, and an instance whose process died is not counted as a worker that does no work (0021, "Why"). The log is kept in S3, so the reason of the exit can still be read after the instance is gone.
- The instance ID in the key: unique, and the same ID that the console and the tags show.
- A failed upload does not keep the instance: losing one log is cheaper than an instance that holds a slot and is paid for.

### The logs

- One line per image gives the time per image for the measurement, and shows on EC2 how the images were shared between the workers.

### Details of a launch

- No component needs to be reached from outside: they talk only through SQS and S3 (assignment p. 2). No key pair and no open port means nothing to protect.

## Options considered and rejected

### Downloading the JAR

- A small Java download program in the machine image: no AWS CLI, but one more program to build and explain.
- A presigned URL in user-data: it carries a session token, which is a credential in user-data (0011).

### The machine image

- Keeping `ocr-base-v1`: it is there already, but it carries Tesseract from the repository, and whether it has the AWS CLI is not known.
- A script that builds the image: repeatable, but for a step that is done once.

### The CPU credit mode

- The default unlimited mode: faster when the credits run out, at an extra cost.
- A t2 type: standard mode by default, but an older generation.

### What user-data does after the process exits

- `shutdown -h now` with no upload: the log is lost with the instance.
- Leaving the instance running: the log can be read, but the instance is paid for, and counted as a worker that does no work.
- Starting the process again in a loop: a failure that will not change fails again.
- A key with a time and a random part instead of the instance ID: no `curl`, but the log cannot be matched to its instance.
- Retrying a failed upload before the shutdown: the instance stays longer, for a log that may not come.

## Consequences

### The machine image

- `ami.id` in `config/app.properties` is updated by the student to the ID of `ocr-base-v2`. A machine image belongs to one region.
- A new `eng.traineddata`, or a new Java, needs a new image.

### The CPU credit mode

- The launch request sets the credit mode only for a t3 type.

### What user-data does after the process exits

- One more folder in the bucket, `logs/` (0006), which the cleanup script must delete.
- A failed upload loses the log of that instance.
- A process that hangs without exiting keeps its instance.

### The logs

- The worker's log grows with one line per image.

### Details of a launch

- An instance cannot be entered with SSH. Its log is read from S3, after the process exits.
