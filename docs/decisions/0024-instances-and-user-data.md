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
- Reopened in task 8.4 of `ec2-deployment`, after the measurement (`docs/experiments/ec2-measurement.md`): two runs of the same work on a `t3.micro` differed by 9.75 times in the mean OCR (6,017 and 617 ms), and AWS gives a T3 instance no launch credits, so a new instance in standard mode starts at a balance of 0 and is limited to its baseline (10% of each vCPU on a `micro`, 20% on a `small` and a `medium`). The decision of the first version of this file, standard for every t3 instance, is replaced below.

### What user-data does after the process exits

- The worker exits with status 1 on a failure that will not change (0021). The manager exits with status 0 after a shutdown on `terminate`, and with status 1 after a failure (0022). Until `scaling-and-lifecycle`, nothing else terminates their instances. Raised as Q14 in the `ec2-deployment` proposal; 0021 left it to `ec2-deployment`.

### The logs

- The output of a process on EC2 is in a file on the instance (0011). The measurement of `ec2-deployment` needs the time of each image, and the worker logs no line for an image that succeeded (P3 of `local-integration`). Raised as Q13 and Q14 in the `ec2-deployment` proposal.

### Details of a launch

- The folders on the instance, the keys of the JARs, a key pair and inbound rules. Raised as Q18 in the `ec2-deployment` proposal.

### The log while the process runs

- `TerminateInstances` does not let user-data run its last commands, so the log of an instance terminated from outside is never uploaded (found in `ec2-deployment`, task 8.2). `scaling-and-lifecycle` adds such terminations: the scale-down (0003), the workers at the manager's shutdown (0008), and the tests. Raised as Q3 in the `scaling-and-lifecycle` proposal; it was an open question (Manager).

## Decision

### Downloading the JAR

- user-data downloads the JAR with `aws s3 cp` of the AWS CLI in the machine image, with the credentials of the instance profile.

### The machine image

- A new machine image, `ocr-base-v2`, from Ubuntu 26.04 LTS x86_64 (0009): Java 17, the AWS CLI, `eng.traineddata` of `tessdata` in `/opt/tessdata` (0014), and the package `time` (for `/usr/bin/time -v` in the measurement).
- It is built by hand in the console, from one instance, and every step is recorded in `docs/experiments/ocr-base-v2.md`, so that it can be built again.

### The CPU credit mode

- A manager of a t3 type is launched in standard mode, and a worker of a t3 type in unlimited mode. The caller of the launcher says which, and the mode is set only for a t3 type.
- The worker's instance type is `t3.small`, and the manager's stays `t3.small`. The worker's type is chosen for the memory in the worst case (the image just under 10 MB needed 730 MB more than an idle process on the student's computer), and not for speed: the speed did not separate `micro` from `small`, since the range between two runs of one type was larger than the difference between the types. `config/app.properties` is the student's, so the value `worker.instance.type=t3.small` is set by the student.
- The visibility timeout of the worker queue (60 seconds), the extension every 20 seconds (0007), the 2 processing threads (0021) and the size limits (0013) stay as they are: an ordinary image took 1 to 10 seconds of OCR on both types, and the memory of a worker with 2 engines on the image of 25 million pixels was 315 to 361 MB.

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

### The log while the process runs

- user-data reads the instance ID before it runs `java`, and starts a background loop that uploads the log every 30 seconds to the same key, `logs/<role>-<instance ID>.log`. After `java` exits, it stops the loop, makes the final upload, and shuts down, as above. The same for a manager and a worker.

## Why

### Downloading the JAR

- One command, with the instance profile, and no code of our own on the instance.

### The machine image

- Only what the system needs: Tesseract from the repository is not used (0010), and a new image is not built on what an experiment left. Recorded steps make it explainable and repeatable.
- By hand: it is built once, so a script would be one more program for a one-time step.
- `time`: its `-v` prints the peak memory of the process when it exits, with nothing else running on the instance.

### The CPU credit mode

- A worker does OCR for minutes, and a new instance has no credits, so in standard mode it would be limited to its baseline (5 to 10 times slower) for the whole of its short life, with images that may then pass the 5 minutes per message (0021). In unlimited mode the cost is the surplus credits, $0.05 per vCPU-hour, which for one run on the sample file is estimated at $0.001 to $0.002, about as much as the instances themselves (`docs/open-questions.md` held the estimate until this decision; it is repeated under the consequences). The student's reason: the workers run for minutes and do not have time to accumulate credits, and the price is negligible.
- The manager mostly waits for queues, so standard mode costs it nothing in speed and keeps it at the price of the instance: no instance that waits can spend above its baseline.
- The decision does not depend on the cause of the difference between the two runs of the `micro` (below): unlimited removes the dependence on credits, so it is right whichever the cause is.

### What user-data does after the process exits

- No idle paid instance, and an instance whose process died is not counted as a worker that does no work (0021, "Why"). The log is kept in S3, so the reason of the exit can still be read after the instance is gone.
- The instance ID in the key: unique, and the same ID that the console and the tags show.
- A failed upload does not keep the instance: losing one log is cheaper than an instance that holds a slot and is paid for.

### The logs

- One line per image gives the time per image for the measurement, and shows on EC2 how the images were shared between the workers.

### Details of a launch

- No component needs to be reached from outside: they talk only through SQS and S3 (assignment p. 2). No key pair and no open port means nothing to protect.

### The log while the process runs

- An instance terminated from outside leaves its log up to its last 30 seconds, so a worker that misbehaved before a scale-down still leaves a trace. The measurement test of `ec2-deployment` already did the same for its worker.
- The cost is one S3 `PUT` per instance every 30 seconds, about $0.0006 an hour per instance at the public price.

## Options considered and rejected

### Downloading the JAR

- A small Java download program in the machine image: no AWS CLI, but one more program to build and explain.
- A presigned URL in user-data: it carries a session token, which is a credential in user-data (0011).

### The machine image

- Keeping `ocr-base-v1`: it is there already, but it carries Tesseract from the repository, and whether it has the AWS CLI is not known.
- A script that builds the image: repeatable, but for a step that is done once.

### The CPU credit mode

- Standard mode for the workers too (the first version of this decision): the cost never goes above the price of the instance, but the speed cannot be predicted: up to 5 to 10 times slower when the balance is 0, which is the balance of every new instance.
- Unlimited mode for the manager too: it would pay surplus for a CPU that it hardly uses, and gain nothing.
- A setting that chooses the mode for a run: the most control, one more setting beyond the six of 0011 and one more thing to explain, for a difference that is cents.
- A t2 type: standard mode by default, but an older generation.
- `t3.micro` for the worker: its memory is enough for ordinary images (315 to 326 MB), but not for the worst case of 0013, and the speed does not favor it.

### What user-data does after the process exits

- `shutdown -h now` with no upload: the log is lost with the instance.
- Leaving the instance running: the log can be read, but the instance is paid for, and counted as a worker that does no work.
- Starting the process again in a loop: a failure that will not change fails again.
- A key with a time and a random part instead of the instance ID: no `curl`, but the log cannot be matched to its instance.
- Retrying a failed upload before the shutdown: the instance stays longer, for a log that may not come.

### The log while the process runs

- Accepting the loss: nothing to build, but a worker that misbehaved before a scale-down leaves no trace.
- A graceful stop of the worker, so that the final upload runs: rejected with it in 0003 ("Scale-down"); a test or the cleanup script would still lose the log.
- The Java process uploads its own log: a second writer of the same object, and code in every component for a job of the script.

## Consequences

### The machine image

- `ami.id` in `config/app.properties` is updated by the student to the ID of `ocr-base-v2`. A machine image belongs to one region.
- A new `eng.traineddata`, or a new Java, needs a new image.

### The CPU credit mode

- The launch request sets the credit mode only for a t3 type, and the launcher takes it from its caller: `Launcher.launch(type, creditMode, tags, script)`; the client passes standard for a manager, the manager's scaling passes unlimited for a worker.
- **The cost.** The instances of one run on the sample file (a `t3.small` manager for about 115 seconds and a `t3.small` worker for about 90 seconds, the times of the full run of task 7.3) cost about $0.0012 at the public price of us-east-1 for Linux, $0.0208 an hour for a `t3.small`. The surplus of unlimited, for the worker: about 1 to 2 credits, one credit being one vCPU-minute at 100% and a vCPU-hour of surplus costing $0.05, that is about $0.001 to $0.002 for the run: the run costs two to three times the price of its instances, a few tenths of a cent. A worker busy at 100% for a whole hour uses 120 credits and earns 24 (a `t3.small`), a surplus of 96 credits, an extra $0.08 on top of $0.0208 for the hour: almost four times the price of the instance. The budget of the account is $50, and exceeding it deactivates the account (`docs/aws-academy-constraints.md`), so a run that is left running (the cleanup script and the shutdown from inside are what prevent it) costs more than before. The estimate uses the public prices; the Academy's own accounting of them was not checked.
- **The hypothesis that was not verified.** The difference of 9.75 times between the two `micro` runs is the factor of a limit to 10% of the CPU, but both instances were new and started at 0, and the second was fast, which the explanation by credits does not account for. The CloudWatch metrics `CPUCreditBalance` and `CPUCreditUsage` of the two instances would show it; the student decided not to check them, because the decision does not depend on the answer. It stays a hypothesis.
- The tests: `LauncherTest` (standard, unlimited, and no mode for a type that is not t3), `ScalerTest` (a worker is unlimited), `TaskRunEc2Test` (a manager is standard). The scenario "A t3 instance is launched in standard credit mode" of `instance-management` became "The credit mode of a t3 instance".

### What user-data does after the process exits

- One more folder in the bucket, `logs/` (0006), which the cleanup script must delete.
- A failed upload loses the log of that instance.
- A process that hangs without exiting keeps its instance.

### The logs

- The worker's log grows with one line per image.

### Details of a launch

- An instance cannot be entered with SSH. Its log is read from S3, after the process exits.

### The log while the process runs

- The log in S3 can be read while the process still runs, up to 30 seconds behind.
- The final upload overwrites the last periodic one. A failed periodic upload is not retried; the next one, 30 seconds later, carries the whole log again.
