# OCR in the Cloud

A distributed OCR system on AWS, in Java 17. Assignment 1 of the Distributed System Programming course at Ben-Gurion University, 2026, published with the lecturer's permission.

## About

A local client submits a file of image URLs. Managers and workers on EC2 download the images, run Tesseract OCR and send back the text, and the client builds an HTML page of every image with its text. The components communicate only through SQS and S3.

- **Elastic.** A client launches a manager only when no manager has room. Each manager launches workers by the depth of its queue (one per n messages, under a global instance cap), scales them down with hysteresis, and shuts itself down after 5 minutes with no clients.
- **Fault tolerant.** A message is deleted only after its work is done, and its visibility timeout is extended by a heartbeat thread. A crashed manager's task returns to a shared queue and another manager finishes it: on EC2, the replacement was launched 28 seconds after the crash, and the output was correct.
- **Concurrent without locks on task state.** The manager runs an actor-style thread pool keyed by task ID, so one task's state is touched by one thread at a time while different tasks run in parallel.
- **A real bug found and fixed.** Over HTTP/2, the downloader's own stream cancel turned an `HTTP 404` into a transient error; the fix records the rejection before the cancel, and a test on a local HTTP/2 server proves it.
- **Measured, not guessed.** The OCR library (Tesseract through bytedeco, 5.4 times faster than Tess4J on Linux), the instance type and the CPU credit mode were each chosen by an experiment on EC2.

**How it was built.** Spec-driven, with [OpenSpec](openspec/) and AI assistance. Every design choice is a decision record in [`docs/decisions/`](docs/decisions/), 24 in all, with the alternatives that were rejected and why; every experiment is in [`docs/experiments/`](docs/experiments/).

**Stack.** Java 17, Maven (four modules), AWS SDK for Java v2 (EC2, S3, SQS), Tesseract 5.5.3 through bytedeco, Jackson, JUnit.

The course's code examples, which the design refers to as `code-examples/`, are not included in this repository.

The rest of this file is the project's report as it was submitted.

Every design choice below points to its decision record in [`docs/decisions/`](docs/decisions/) (written as `0001`, `0002`, …) or to the experiment that measured it in [`docs/experiments/`](docs/experiments/). Every number in this file comes from a real run; where something was not tested on AWS, it says so.

## 1. Author

Ori Schwartz ([OriSchwartz123](https://github.com/OriSchwartz123)).

## 2. How to run

### What you need

- Java 17 or later (the build compiles for 17, 0009). Maven is not needed: the Maven Wrapper (`mvnw`, `mvnw.cmd`) is in the repository.
- An AWS Academy Learner Lab session. The system uses one region, `us-east-1` or `us-west-2` (0009).
- A machine image (AMI) with Java 17, the AWS CLI and `eng.traineddata` (below).

### Build

```
mvnw.cmd clean verify          (Windows)
./mvnw clean verify            (Linux, macOS)
```

This builds the four modules (`common`, `local-app`, `manager`, `worker`, 0009) and copies `local-app.jar`, `manager.jar` and `worker.jar` to `dist/`. The OCR tests run only when `eng.traineddata` is in `tessdata/` at the root of the repository or in the folder of `TESSDATA_PREFIX`; otherwise they are skipped and the build still succeeds (0014). Tests against AWS run only on request (`-Paws-tests`).

### Credentials

- The client reads its credentials **only** from the standard AWS credentials file (`~/.aws/credentials`), profile `default`, or the profile named by `AWS_PROFILE`. Copy them from **AWS Details** in the Learner Lab at the start of every session; they expire with the session (0009, `docs/aws-academy-constraints.md`).
- No credentials go into the code, the settings file, user-data, messages or the repository. The manager and the workers get their permissions from `LabInstanceProfile` (0009, 0011).
- If the file has no credentials for the profile, the client says so and exits with status 1 before any call to AWS (0009). If they have expired, it says to start a new session and exits with status 1 (0020).

### Settings: `config/app.properties`

Copy `config/app.properties.example` to `config/app.properties` (git ignores it) and fill in all six values. It holds non-secret settings only (0011):

| Key | Meaning | Our value |
|---|---|---|
| `aws.region` | `us-east-1` or `us-west-2`; must be the region of the machine image | `us-east-1` |
| `s3.bucket` | the system's bucket | a unique name of your own (below) |
| `ami.id` | the machine image of the manager and the workers | the ID of your `ocr-base-v2` |
| `manager.instance.type` | instance type of a manager | `t3.small` |
| `worker.instance.type` | instance type of a worker | `t3.small` |
| `instances.global.cap` | the most instances at one time, 4 to 19 | `9` |

- **Choose a unique `s3.bucket`.** S3 bucket names are global, shared by every AWS account. A name that another account owns gives `AccessDenied`; this happened to us in `local-integration` (`docs/experiments/local-integration.md`). The client creates the bucket if it does not exist (0006).
- **We recommend `instances.global.cap=9`.** AWS Academy allows at most 9 running instances per region, and 20 instances deactivate the account (`docs/aws-academy-constraints.md`). Each manager may run at most the cap minus 3 workers, 6 with a cap of 9 (0003).
- **Do not set the cap close to 19.** Every launcher counts the system's instances and then launches one, and refuses at the cap (and never above 19), but the count and the launch are not one atomic step. Two launchers that count at the same moment (two clients, a client and a manager, or two managers) can both see the same free slot and both launch. With a cap of 9 the overshoot stays far below 20; with a cap close to 19 it can pass 20 and deactivate the account (0003, "Two launchers that count at the same moment").
- The settings file is read from `config/app.properties` relative to the working folder, so run the client from the root of the repository.

### The machine image (AMI)

We use our own image, `ocr-base-v2` (`ami-0247297c5341a7583`, `us-east-1`): Ubuntu 26.04 LTS x86_64, Java 17, the AWS CLI v2, `eng.traineddata` of `tessdata` in `/opt/tessdata`, and the package `time` (0024, 0014). The JARs are **not** in the image: every instance downloads its JAR from S3 when it starts, so a code change needs no new image (0009).

The assignment (p. 5) suggests an image that also holds the JARs, and downloading them in user-data only if an image cannot be created. We download them on every start although creating an image is possible, for two reasons: a code change does not need a new image, and there is no risk that a manager and workers run a version different from the client's, because all of them take the JARs that the client uploaded to S3. The price is the download on every start, which is inside the 23 to 28 seconds measured from the launch until the process was up. To put the JARs in the image instead, copy them to `/opt/dsp-ocr` while building the image, and remove the download from user-data (0009).

A machine image belongs to one region (0024), and this one is in the student's account. To build it again, the steps of `docs/experiments/ocr-base-v2.md` in short:

1. In the console, launch an Ubuntu Server 26.04 LTS x86_64 instance (we used `t3.micro`, 8 GiB) with the instance profile `LabInstanceProfile`. EC2 Instance Connect needs SSH open from `0.0.0.0/0` on this build instance only (`docs/experiments/aws-environment-test.md`); the system's own instances have no key pair and no inbound rule (0024).
2. Connect with EC2 Instance Connect and run:
   ```
   sudo apt-get update
   sudo apt-get install -y openjdk-17-jre-headless time unzip curl
   cd /tmp && curl -s "https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip" -o awscliv2.zip
   unzip -q awscliv2.zip && sudo ./aws/install
   sudo mkdir -p /opt/tessdata
   sudo curl -L -s -o /opt/tessdata/eng.traineddata https://github.com/tesseract-ocr/tessdata/raw/main/eng.traineddata
   sha256sum /opt/tessdata/eng.traineddata
   ```
   The SHA-256 must be `daa0c97d651c19fba3b25e81317cd697e9908c8208090c94c3905381c23fc047` (23,466,654 bytes), the file we tested; the `main` branch can change.
3. Check: `java -version` (17), `aws --version`, `aws s3api head-bucket --bucket <your bucket>` (exit status 0, with the instance profile and no keys), `/usr/bin/time -v true`. Then clean up: `rm -rf /tmp/aws /tmp/awscliv2.zip; sudo apt-get clean`.
4. Actions → Image and templates → Create image, named `ocr-base-v2`. Wait until it is `available`, terminate the build instance, and put the new ID in `ami.id`.

### Run

From the root of the repository:

```
java -jar dist/local-app.jar inputFileName outputFileName manager-clients-n worker-files-n [terminate]
```

For example, the run of section 3:

```
java -jar dist/local-app.jar samples/input-example.txt samples/output-sample.html 1 5 terminate
```

- The client checks its arguments before any call to AWS: the output folder exists, the output name is not empty, not a folder and not the input file, and the input file has at least one link (0019, 0023).
- If no manager is available, the client uploads `manager.jar` and `worker.jar` from its own folder (`dist/`) to `jars/` in the bucket, only when they are missing there or differ (size and ETag), and launches a manager (0009). The first run after a build uploads about 107 MB.
- If the system is full (the cap is reached and no manager is available), the client says so and exits with status 1; try again later (0003, 0020).
- Exit status 0 means the HTML was written. Any failure prints what failed and what was left in AWS, with status 1 (0020).

### The cleanup script

Run it at the end of every session, and between versions, before new JARs are uploaded, so that components of different versions never run together (0008, 0012). It needs no AWS CLI: it is a second main class of the same JAR, and reads `config/app.properties` and the credentials file as the client does (0008):

```
java -cp dist/local-app.jar dsp.ocr.localapp.Cleanup [--yes]
```

- It first prints a preview of everything of the system that it would terminate or delete, in `us-east-1` and `us-west-2`, and changes nothing. It deletes only after you type `yes`, or at once with `--yes`. Any other answer deletes nothing, with status 1.
- It terminates (never stops) every instance with the tag key `dsp-ocr:role` and waits up to 5 minutes until all are `terminated`; then deletes every queue named `dsp-ocr-*`, including the shared input queue; then every object in the bucket (`tasks/`, `jars/`, `logs/`) and any bucket `dsp-ocr-test-*` that a test left. The bucket of `s3.bucket` stays, empty. It never touches a machine image and never launches an instance (0008).
- At the end it lists what of the system is left, and exits with status 0 only if nothing is (0008).
- **Download the logs from `logs/` first** if you need them: the script deletes them (0024).
- **Wait a minute before running a client again.** SQS does not allow creating a queue with the name of a queue deleted in the last 60 seconds, so a client started sooner fails on `dsp-ocr-input` (0008). The next client also uploads the JARs again, about 107 MB.

Tested on the real system after the run of section 3: `no` deleted nothing (status 1); `yes` deleted the shared input queue and 28 objects, kept the bucket and the image, and reported nothing left (status 0) (`docs/experiments/cleanup.md`).

## 3. Run details

The run on the sample input file, on 2026-11-15, as an examiner would run it (`docs/experiments/final-run.md`):

```
java -jar dist/local-app.jar samples/input-example.txt samples/output-sample.html 1 5 terminate
```

| | |
|---|---|
| Machine image | `ocr-base-v2`, `ami-0247297c5341a7583` (`us-east-1`) |
| Manager instance type | `t3.small`, credit mode **standard** |
| Worker instance type | `t3.small`, credit mode **unlimited** |
| `manager-clients-n` | 1 |
| `worker-files-n` (n) | 5 |
| Lines in the input file | 24 |
| Global instance cap | 9 |
| Instances launched | 6: one manager and 5 workers (m = ceil(24 / 5) = 5) |
| Exit status | 0 |
| **Total time** | **1 minute 45.3 seconds** (`time` of the command) |

- Of the 1:45, 42 seconds came before the manager was launched: the client uploaded the two JARs (about 107 MB) because `dist/` held a new build. This is paid once per new version (0009). From the launch of the manager to the done message: 56 seconds.
- The output is [`samples/output-sample.html`](samples/output-sample.html): 24 entries, one per line of the input file. 12 are images with their text; 12 are error lines (link and a short description), for links that no longer exist or are not images, such as `HTTP 404` and `host not found` (0013, 0018).
- Why these credit modes: a new t3 instance has no CPU credits, so in standard mode a worker would be held to its baseline (20% of each vCPU on a `small`) for its whole short life. Unlimited costs about $0.001–0.002 extra per run on the sample file. The manager mostly waits on queues, so standard costs it nothing (0024, `docs/experiments/ec2-measurement.md`).
- Why `t3.small` for the worker: memory in the worst case, not speed. Two runs on one `t3.micro` differed by about 10 times, more than `micro` and `small` differed (0024, `docs/experiments/ec2-measurement.md`).
- Read from EC2 about a minute after the client exited, all six instances were `terminated`, each by itself, and none of the system was left in either region (`docs/experiments/final-run.md`).

## 4. How the system works

### The components

- **Local application (client)**, on the user's computer. Uploads the input file, makes sure a manager is available (launching one if needed), sends a new task, waits for the done message, builds the HTML, and cleans up its own queue and folder. With `terminate`, it tells every manager to shut down (0001, 0002, 0006, 0008).
- **Manager**, on EC2. Receives tasks from the shared input queue, splits each into one image task per link, launches workers by the number of messages, collects the OCR results, writes the summary file, and sends the done message (0001, 0003, 0005, 0022). Several managers may run in parallel (0015).
- **Worker**, on EC2. Receives image tasks from its manager's worker queue, downloads the image, runs OCR (Tesseract 5.5.3 through bytedeco, 0010), uploads the text to S3, and sends an OCR result (0007, 0013, 0021).
- **The cleanup script**, on the user's computer (section 2).

They communicate only through SQS and S3. Managers also publish their state in EC2 tags, which clients and workers read (0002)..

### Components and queues

```
                         Local application (client) ── one per run
                          │                     ▲
        new task,         │                     │  done message
        terminate         ▼                     │
              ┌────────────────────┐   ┌──────────────────────────────┐
              │ dsp-ocr-input      │   │ dsp-ocr-response-<task ID>   │
              │ shared by managers │   │ one per client               │
              └────────────────────┘   └──────────────────────────────┘
                          │                     ▲
                          ▼                     │
                  ┌─────────────────────────────────────┐
                  │ Manager (EC2), one or more          │
                  │ tags: status, clients, heartbeat    │
                  └─────────────────────────────────────┘
                     │ image tasks              ▲ OCR results
                     ▼                          │
     ┌────────────────────────────────┐  ┌────────────────────────────────┐
     │ dsp-ocr-worker-<manager ID>    │  │ dsp-ocr-results-<manager ID>   │
     │ one per manager                │  │ one per manager                │
     └────────────────────────────────┘  └────────────────────────────────┘
                     │                          ▲
                     ▼                          │
                  ┌─────────────────────────────────────┐
                  │ Workers (EC2), 2 threads each       │
                  └─────────────────────────────────────┘

  S3 bucket:  jars/manager.jar, jars/worker.jar
              tasks/<task ID>/input.txt, texts/<line number>.txt, summary.jsonl
              logs/<role>-<instance ID>.log
```

- One shared input queue: every manager can handle every task, so a full manager simply does not receive, and the task of a crashed manager returns to the queue for another (0001).
- A worker queue and a results queue per manager: each manager scales its own workers, and results come back to it with no routing (0001).
- A response queue per client: each response has exactly one reader (0001).
- Texts are always in S3, never in a message: no message size limit, and one code path (0006).

### A full run, step by step

1. The client checks its arguments and its credentials, then generates a UUID: the task ID, the client ID, and the name of its response queue (0005, 0009, 0019).
2. It creates the bucket and the shared input queue if they do not exist, uploads the input file to `tasks/<task ID>/input.txt`, and creates its response queue (0001, 0006).
3. It reads the managers' tags once. A manager is **available** if its instance is `pending` or `running`, its status is `active` or `starting`, its heartbeat is within the last 90 seconds of the client's clock (3 minutes while `starting`), it is not marked for shutdown, and it has free capacity (0002).
4. If none is available, it uploads the JARs if needed, counts the system's instances against the global instance cap, and launches a manager with `LabInstanceProfile`, shutdown from inside set to terminate, and the tags `starting`, 1 client and its capacity in the launch request itself, so a second client sees it at once (0002, 0003, 0008, 0009). The new manager uses this client's `worker-files-n` and `manager-clients-n` (0004).
5. It sends the new task message to the shared input queue (0001, 0005).
6. The manager's instance boots; user-data downloads `manager.jar` from S3 and runs it (0009, 0024). The manager creates its two queues, tags its instance `active`, and starts its heartbeat: a new time in its tag every 30 seconds (0001, 0002).
7. The manager receives the task only when it has free capacity, keeps the message invisible, and extends it every 20 seconds until the task is done (0001, 0007).
8. It downloads the input file and sends one image task per link to its worker queue: task ID, line number, link (0005, 0023).
9. Its scaling thread computes m = ceil(messages in the worker queue / n) and target = min(m, cap − 3, k + free slots), where k is its own workers, and launches target − k workers, one per call, each after a fresh count (0003).
10. Each worker boots, downloads `worker.jar`, and runs 2 processing threads (0021). A thread receives an image task, checks the receive count (more than 3 → "failed after 3 attempts"), downloads the image within the size limits (10 MB, 25 million pixels), and runs OCR, while a scheduler thread extends the message every 20 seconds (0007, 0013, 0021).
11. The worker uploads the text to `tasks/<task ID>/texts/<line number>.txt`, sends an OCR result, and only then deletes the image task. A permanent error (for example `HTTP 404`) is sent as an error result and the message deleted; a transient one releases the message for another attempt (0006, 0007, 0013).
12. The manager records each result by task ID and line number, then deletes it. A duplicate only updates the same line (0005, 0007).
13. When every line has a result, the manager writes `tasks/<task ID>/summary.jsonl` (one JSON line per image, with the S3 location of the text or the error), sends the done message, and only then deletes the task message (0006, 0007, 0017).
14. Meanwhile the client waits on its response queue with long polling; once a minute it checks that some manager is live, and launches one if none is (0008).
15. The client receives the done message, reads and checks the whole summary file, then reads the texts one by one and writes the HTML (escaped, UTF-8) to a temporary file that it renames to `outputFileName` (0018, 0019).
16. Only then it deletes the done message, its response queue and its task folder (0006, 0007).
17. With `terminate`, it sends a `terminate` message and tags every manager `dsp-ocr:marked-for-shutdown` (0008).
18. The manager shuts down (section 5.6). With no `terminate`, it shuts down after 5 minutes with no clients, and scales its workers down before that (0003, 0008).

## 5. The mandatory questions

### 5.1 Security

- **No credentials anywhere in the system.** The client reads only the standard credentials file; the manager and the workers use only `LabInstanceProfile`. Each component has exactly one source of credentials, set in the code, and never the SDK's default chain, so credentials can never be picked up silently from an environment variable or another source (0009).
- **Nothing secret in user-data or messages.** user-data carries only the six non-secret settings and the queue URLs (0011). We rejected presigned S3 URLs, both for downloading the JARs and in the measurements, because they carry a session token (0013, 0024).
- **No way in.** The system's instances have no key pair and no inbound rule; nothing needs to reach them, since everything goes through SQS and S3 (0024).
- **The repository.** `config/app.properties` is git-ignored even though it holds no secret, along with credentials files and keys. Before every commit the changes are scanned for credentials.
- **OCR text is untrusted input.** Every text is HTML-escaped before it goes into the output, since OCR text can contain characters that break HTML (0006, 0018).
- **Account safety.** The code refuses to launch past the global instance cap, and never past 19 instances whatever the settings say, because 20 deactivate the AWS Academy account (0003). Instances terminate themselves when their process ends (0024).

### 5.2 Scalability: 1 million, 2 million, 1 billion clients

We tested at most two clients at a time (on one computer, `docs/experiments/local-integration.md`) and at most 6 instances on EC2 (`docs/experiments/final-run.md`). What follows is what the design does as the number of clients grows, not a measurement.

What does **not** grow with the number of clients:

- **Per client:** one response queue and one task folder. Its cost does not depend on how many other clients there are. We rejected a shared response queue, where every message would be received about C times with C waiting clients (0001).
- **Per manager:** a pool of min(manager-clients-n, 4) threads, however many tasks it holds; a large file is split in jobs of 50 links, so it never blocks other clients' tasks (0022).
- **Managers are interchangeable:** any manager can take any task from the shared input queue, and a new client launches a new manager when the others are full (0001, 0002). A message-ID collision between clients is negligible: IDs are random 128-bit UUIDs (0005).
- **One bucket**, with a folder per task: a bucket per client would hit the account's bucket limit (0006).

What **does** limit it:

- **The global instance cap.** In AWS Academy it is 9 instances per region; by the assignment, at most 19. That bounds the number of managers and workers, and so the throughput, whatever the number of clients. When the cap is reached and no manager has room, a new client reports that the system is full and exits (0003). With a million clients, almost all of them would get this answer; a waiting queue for clients is a possible improvement (`docs/improvements.md`).
- **EC2 API calls.** Every client reads the tags at startup and once a minute while it waits, and every worker reads its manager every 30 seconds. With a million clients this hits the EC2 API rate limit (0002, 0008).
- **SQS.** One response queue per client; a limit on the number of queues in an account was not checked (0001, `docs/open-questions.md`). The manager sends one `SendMessage` per link; `SendMessageBatch` would cut that by 10 (0022, `docs/improvements.md`).
- **One region.** Deployment across two regions (a cap of 18) is a possible improvement (0009, `docs/improvements.md`).

What we did measure on EC2 is small: three clients at once gave three managers and three workers, 6 instances, under the cap of 9 (`docs/experiments/three-managers.md`). It shows that the managers are interchangeable and that clients that start together do not interfere; it says nothing about thousands of clients.

So 2 million clients behave like 1 million: twice the queues and calls, and the same cap. 1 billion is the same again: the design has no per-client state at the manager beyond its active tasks, but the account limits (instances, API rate, queues) would stop it long before. The design scales out wherever the account lets it launch more instances.

### 5.3 Persistence and failures

**A node dies.**
- A worker dies in the middle of an image: it never deleted the message, so the message returns to the worker queue when its visibility timeout (60 seconds) ends, and another worker takes it (0007).
- A manager dies: it stops extending its task messages, they return to the shared input queue, and another manager takes them. Its workers see that its instance has ended, delete its two queues and end (0008). If no live manager is left, the waiting clients' safety net launches one within a minute (0008). Tested on EC2 in E3: manager 1 was terminated from outside in the middle of a task; its worker ended by itself; the client's safety net launched manager 2 28 seconds after the crash; manager 2 finished the task, and the output was correct (`docs/experiments/ec2-lifecycle.md`). The work the dead manager had done is redone (0008).
- An instance dies and is restarted by the Academy at the next session: user-data runs only on the first launch, so its software would not run. That is why every instance terminates on shutdown, never just stops, and why the cleanup script exists (0008, `docs/experiments/aws-environment-test.md`).

**A node stalls.**
- An image that hangs in OCR: the worker stops extending a message after 5 minutes; it returns to the queue, and after 3 receives it ends as "failed after 3 attempts" (0007, 0021). An image that crashes the process is ended the same way, by the receive count (0007).
- A manager that is alive but stuck: its heartbeat stops changing; a worker calls it dead after three reads 30 seconds apart with no change (0002, 0008). This path is tested on the fakes only, not on EC2 (`docs/experiments/ec2-lifecycle.md`).
- A manager that is slow is not mistaken for dead: the heartbeat has its own thread (0002).

**Broken communication.**
- Every AWS call is retried by the SDK, `RetryMode.STANDARD`, 3 attempts in total, set explicitly in every component (0020).
- After that, each component goes on where a later attempt may succeed (a failed receive waits 20 seconds; a failed upload or send releases the message) and stops only on a failure that will not change: its own queue is gone, expired credentials, or a missing permission (0020, 0021, 0022).
- A worker never treats a failed read of EC2 as a missed heartbeat, so an EC2 outage cannot make every worker delete a live manager's queues (0008).

**Messages.**
- Every message is deleted only after its work is done, so a crash causes at most a duplicate, and duplicates are harmless because results are identified by task ID and line number (0005, 0007).
- A task can reach two managers (at-least-once delivery). The client deletes its response queue after the first done message; the second manager's done message then fails, and that manager ignores the error and deletes the task folder its workers wrote again (0001, 0006).
- A message that cannot be decoded is logged and deleted on its first receive, by every consumer, instead of returning forever (0012).
- A missing input file ends the task with a done message that carries the error, so the client does not wait forever (0005, 0022). Tested on EC2 (`docs/experiments/ec2-full-run.md`).

### 5.4 Threads

Where we use threads, and why:

- **Manager** (0022, 0002, 0003, 0008):
  - an input thread and a results thread that only receive, each with a long poll;
  - a pool of min(manager-clients-n, 4) threads, keyed by the task ID: the work of one task runs in sequence, and different tasks run in parallel. Exactly one thread at a time sees a task's state, so exactly one summary file and one done message are sent, with no lock on the task (the `ActorThreadPool` approach);
  - one scheduler thread that extends the task messages;
  - a heartbeat thread, every 30 seconds, which also checks for the shutdown mark and for 5 minutes with no clients;
  - one scaling thread, every 30 seconds: all launches come from one thread, so two computations never launch into the same free slot.
- **Worker** (0021, 0008):
  - 2 identical processing threads, each with its own OCR engine, so a slow download stalls only one of them. 2 matches the 2 vCPUs of the t3 types, and with 2 engines a worker took 315 to 361 MB (`docs/experiments/ec2-measurement.md`);
  - one scheduler thread that extends every message in process. It catches every error, since an exception would silently cancel all its later runs;
  - one watch thread that reads its manager's instance every 30 seconds.

Where we deliberately do **not**:

- **Client:** one thread. The safety net runs in the waiting loop between two receives, not in a thread of its own (0008).
- **No thread per task** at the manager: threads would grow with the clients (0022).
- **No shared OCR engine** between worker threads (0021).
- **No thread count from the number of CPUs:** that would start 24 engines (about 3 GB) on the student's computer (0021).

### 5.5 More than one client at the same time

- Each client has its own task ID, response queue and task folder, so clients never read each other's responses or files (0001, 0005, 0006).
- A second client that finds a manager with room sends its task to the shared input queue and does not launch another manager. A manager the first client has just launched is already tagged `starting` with 1 client, so the second client sees it (0002).
- If every manager is full, the client launches another manager, within the cap (0002, 0003).
- A manager serves several tasks in parallel: one worker queue holds the image tasks of all of them, and the results are matched by task ID and line number (0003, 0005, 0022).
- A client that joins a manager is served with the `worker-files-n` of the client that launched it (0004).

**Tested on one computer:** two clients at the same time against one manager and two workers, with real SQS and S3: both tasks were active in the manager at the same time, on two threads, and both outputs were correct; then client B's `terminate` shut the manager and the workers down (`docs/experiments/local-integration.md`).

**Tested on EC2:** three clients at the same time, each with `manager-clients-n` = 1 and `worker-files-n` = 25. They gave three managers, each with one worker, and every task was handled by exactly one manager; all the instances ended `terminated` (section 6.3, `docs/experiments/three-managers.md`). The clients did not share one manager here, since each launched its own.

**Not tested on EC2:** two or more clients served by one manager at the same time (`manager-clients-n` of 2 or more), and a `terminate` with several managers running (`docs/open-questions.md`).

### 5.6 Termination

With `terminate`, after its own output is written (or after any failure, except expired credentials) (0008, 0020):

1. The client sends a `terminate` message to the shared input queue, and tags **every** manager `dsp-ocr:marked-for-shutdown`. The message reaches only one manager; the tag reaches them all. The message is kept because the assignment asks for it (0008).
2. Each manager sees the mark in its next heartbeat round (or receives the message), marks itself `shutting-down`, and stops receiving tasks; a task that arrives during the shutdown is released for another manager (0008).
3. It waits until all the results of the tasks it already has have arrived (0008).
4. It terminates its workers (0008).
5. It writes the summary files and sends the done messages (0008).
6. It deletes its worker queue and results queue, and exits. user-data uploads its log to S3 and shuts the instance down, which terminates it (0008, 0024).

- A `terminate` message left in the queue does not shut down a manager launched later: a manager ignores a `terminate` sent before its own launch time, both by the AWS clock (0008). Tested on EC2, including a `terminate` sent while the instance was booting (`docs/experiments/ec2-manager-start.md`).
- Without `terminate`, a manager shuts down after 5 minutes with no clients, by the same procedure (0008). E4 on EC2: the manager shut down 329 seconds after its last task (`docs/experiments/ec2-lifecycle.md`).
- Whatever is left (a crashed client's queue, files, logs) is removed by the cleanup script (0008).

### 5.7 System limitations

- **Instances:** 9 running per region in AWS Academy, 32 vCPUs, and 20 at once deactivate the account (`docs/aws-academy-constraints.md`). The cap is a setting from 4 to 19, with 9 in our runs; each manager may run at most cap − 3 workers (0003). All of the system's instances in every state but `terminated` are counted, since a stopped instance comes back at the next session (0003).
- **Sessions:** 4 hours; the credentials file must be refreshed every session (0009). A client whose credentials expire stops with a clear message (0020). The budget is $50 (`docs/aws-academy-constraints.md`).
- **One region**, and x86_64 instances only, because of the OCR library's native code (0009, 0010).
- **SQS:** a task message can be kept invisible for at most 12 hours, so a task can run at most 12 hours (0001). The message size limit and the number of queues per account were not checked (`docs/open-questions.md`).
- **Images:** at most 10 MB and 25 million pixels (0013). See section 7 for what these limits do not bound.
- **Downloads:** 15 seconds to connect, 30 seconds per request (0013).

### 5.8 Are all the workers working hard?

**Not on the sample file.** In the run of section 3, the manager launched 5 workers (m = ceil(24 / 5) = 5), but **only 2 processed images**: one processed 18, the other 6. The other three started their processes after the work was done, found the queue empty or nearly empty, and the manager terminated them with no image (`docs/experiments/final-run.md`).

Why: a worker takes about 22 to 28 seconds from the launch of its instance to the start of its process, and the 24 images then took 8 seconds in all. The first two workers finished before the others were ready. The formula of the assignment (0003) counts the messages at the moment of the decision, not the boot time against the processing time, so for a task this small the extra workers are cost with no work. A possible improvement is to weigh the boot time before launching (`docs/improvements.md`).

How the work is spread when there is enough of it:

- Workers pull from a shared queue; nothing assigns a message to a worker. A free thread takes the next message, so a faster worker simply takes more, as the 18 against 6 shows (0001).
- Each worker runs 2 threads, one per vCPU (0021).
- On a transient error a worker releases the message at once (visibility timeout 0), so the next free thread, of any worker, can try it again without waiting for the timeout (0007).
- Scale-down keeps one spare worker (margin 1), so that a new task does not wait for a boot; idle workers beyond that are terminated after about 90 seconds (0003). E4 on EC2: one worker was terminated 86 seconds after the task finished (`docs/experiments/ec2-lifecycle.md`).

### 5.9 Is the manager doing more than it should?

No. The manager only coordinates (0006):

- It splits a task into image tasks, launches and terminates workers, records results, writes the summary file, and sends the done message.
- It never downloads an image or a text, never runs OCR, and never builds HTML. The summary file holds the S3 locations of the texts, not the texts (0006).
- OCR, the image download and the text upload are the worker's (0007, 0013). The HTML is the client's (0006, 0018).
- It does not launch managers (0002), and it does not decide n per task: it uses the n of the client that launched it (0004).

### 5.10 Is the system truly distributed?

- **Who waits for whom:** the client waits for its done message, by design; it has no fixed timeout, since a large file can legitimately take long (0008). The manager does not wait for any one worker: it records results as they arrive, from any worker, and a task never waits for another task (0022). A worker waits for nothing but its queue. The one deliberate wait: a manager that is shutting down holds its done messages until all its results are in, in the order of the assignment (0008).
- **No single component holds the system's state.** Tasks wait in the shared input queue, not in a manager; any manager can take any task, and a crashed manager's task returns there (0001, 0008). The registry of managers is their own EC2 tags, which each manager writes only for itself, so no write overwrites another's (0002).
- **No shared clock is trusted.** Workers judge a manager by the change of its heartbeat, never by comparing times (0002). The client compares the heartbeat with its own clock with a margin of 90 seconds (0002). The `terminate` rule compares two times of the same AWS clock (0008).
- **Recovery needs no one to track anyone:** a failure is undone by the visibility timeout of the queue (0007, 0008).

## 6. Beyond the requirements

### 6.1 Races between clients that launch a manager

The assignment allows us to assume that there are no races between clients (assignment p. 8; 0001). The design still narrows them where it cheaply can:

- **Two clients, one booting manager.** A manager writes its own tags only when its process starts, about a minute after its launch (53 seconds in `docs/experiments/ec2-manager-start.md`). In that window a second client would find no manager and launch another. So the launching client sets the tags `starting`, 1 client, its capacity and a heartbeat **in the launch request itself**: the instance is never seen without them, and a starting manager is considered live for 3 minutes (0002).
- **Why 1 client and not 0:** with `manager-clients-n` = 1, a second client would see a free slot in a manager that is going to take only the first task (0002).
- **Two clients that read the tags at the same moment**, before either has launched, both launch a manager. This is allowed (0015): both managers read the same shared input queue, each takes a task, and a manager that gets no task shuts down after 5 minutes with no clients (0001, 0008). **This happened on EC2** with three clients that started within 6 seconds: all three read the tags before any manager was launched, all three uploaded the JARs at the same time, and each launched its own manager, 16 seconds apart at most. Each manager took one task and nothing went past the cap; the most instances at one moment was 6 (section 6.3, `docs/experiments/three-managers.md`). In that run every manager got a task, so the case of a manager with no task was not exercised.
- **The count against the cap** is made right before every launch, one instance per launch call, so the count is never older than one launch (0003). Still, two launchers that count at the same moment can each see the same free slot and each launch into it. The assignment allows us to assume that there are no such races between clients (assignment p. 8), so we did not add a lock; we documented it, and recommend a cap of 9, with which the overshoot stays far below 20 (section 2; 0003, "Two launchers that count at the same moment"). The assumption is about clients: a client and a manager, or two managers, can also count at the same moment, and with a cap of 9 that too stays far below 20.
- **The shared input queue and the bucket** are created by any client that does not find them; creating the bucket again is not an error (`docs/experiments/aws-environment-test.md`).

### 6.2 The choice of the OCR library

We compared three libraries on the same images, on Windows and on an EC2 `t3.small` with Ubuntu (`docs/experiments/ocr-comparison.md`, 0010):

- **Tess4J 5.20.0 against bytedeco tesseract 5.5.3-1.5.14**, the same Tesseract engine through two Java wrappers.
  - On Windows, where both used Tesseract 5.5.3 and the same `eng.traineddata`, the texts were identical.
  - On Linux, Tess4J used Tesseract 5.5.0 from Ubuntu, and the texts differed slightly, with neither one consistently better.
- **Speed per image**, 12 images with text:
  - On Linux, bytedeco about 235 ms against about 1,260 ms for Tess4J, 5.4 times faster.
  - On Windows, about 204 ms against 404 ms, 2 times faster.
  - The main reason: Tess4J creates the native engine on every call, while bytedeco creates it once.
- **Memory on Linux:** about 123 MB of process RSS against 164 MB.
- **JAR size:** 15.7 MB against 28.7 MB, even with native libraries for both Windows and Linux.
- **Nothing to install:** bytedeco carries Tesseract and Leptonica inside its JAR. Tess4J needs Tesseract installed on Linux.
- **javaOCR 1.0** needs training images for every character, and ships none.
- **Asprise** was checked on paper only: its trial license is for evaluation, 30 days, and its trial does not read OCR-A and OCR-B, which most of the sample file is.

Chosen: Tesseract 5.5.3 through bytedeco, with native libraries for `windows-x86_64` and `linux-x86_64` only (0010), and `eng.traineddata` of `tessdata` in the machine image (0014).

### 6.3 Demonstrating three managers in parallel

The staff may run 2 or 3 managers at once (0015). **We ran three managers in the cloud**, on 2026-11-15 (`docs/experiments/three-managers.md`, logs in `docs/experiments/three-managers/`). The recipe (`docs/roadmap.md`, item 12), and what happened:

- Run three clients at the same time, each with `manager-clients-n` = 1 and `worker-files-n` larger than the number of lines of its input file (25 for the sample file of 24 lines; any n above 24 gives the same result). We ran exactly this, on `samples/input-example.txt`, with no `terminate`.
- **Result:** 3 managers, each with exactly one worker, all `t3.small`: 6 instances, and 6 was the most that ran at one moment (computed from the launch and termination times of EC2). Each manager took exactly one of the three tasks, and each worker processed all 24 lines of its manager's task. Every instance ended `terminated`, and none was left in `us-east-1` or `us-west-2`.
- **Why three managers.** The three clients started within 6 seconds, and each read the managers' tags before anyone had launched a manager, so each found none and launched its own. This is the case of "two clients that read the tags at the same moment" (section 6.1), and not the case of a full manager. All three also uploaded the JARs to `jars/` at the same time. With `manager-clients-n` = 1, a client that reads the tags later finds a manager that is full (`starting` with 1 client, capacity 1) and launches its own as well (0002, 0004); that order was not the one that ran.
- With n larger than the number of lines, m = ceil(24 / 25) = 1, so each manager launches one worker: 3 managers and 3 workers, 6 instances under the cap of 9 (0003). This is what the logs show.
- **The managers shut down by themselves.** There was no `terminate`: each manager shut down 320 to 329 seconds after its last task, by the rule of no clients for 5 minutes (0008), terminated its worker, and ended.
- **The output.** All three clients were given the same output file, by a mistake in the run, so they wrote it a few seconds apart. The file that is left is whole and byte-identical to `samples/output-sample.html`, the output of the run of section 3. That is also a check of 0019 (a temporary file, then a rename) in a real situation. The outputs of the other two clients were overwritten, so they were not compared.
- **Why a small n can prevent the third manager:**
  - The per-manager worker cap is 6, and it reserves a slot for only one more manager with one worker (0003).
  - With n = 1, the first manager launches min(24, 6, free slots) = 6 workers: 7 instances. The second manager is the 8th instance and takes the last slot for its worker: 9.
  - A third client then finds the cap full, reports that the system is full, and exits (0003).
  - Whether that happens depends on timing. With a large n the total stays at 6 whatever the timing, so the demonstration is repeatable. We did not run the recipe with n = 1.

### 6.4 The AWS Academy environment, checked before the code

Before any deployment code we checked in the lab what the design depends on (`docs/experiments/aws-environment-test.md`):

- An instance with `LabInstanceProfile` reads S3 with no key on it.
- Creating our own machine image is allowed.
- user-data with anything before `#!/bin/bash` silently does not run.
- user-data runs only on the first launch, not after a restart.
- t3 instances can be launched in standard credit mode.
- Instances require IMDSv2.

Later checks on the real services:

- The SDK's standard retry strategy makes 3 attempts.
- Expired credentials give the code `ExpiredToken` in SQS (HTTP 403) and in S3 (HTTP 400).
- An extension with the receipt handle of a deleted message gives `InvalidParameterValue`, a code on no documented list (0021).

## 7. Known limitations

Each of these was found or decided on purpose, and is accepted:

- **A marked manager can cause an unneeded manager** (0002, 0008). A client whose task is running at a manager that another client marked for shutdown finds no live manager, and its safety net may launch one. That manager receives no task, since the marked manager holds it and finishes it, and it shuts down after 5 minutes with no clients. Correctness is not affected; the cost is one instance for about 5 minutes. A possible fix is in `docs/improvements.md`.
- **Two launchers that count at the same moment can pass the cap** (0003). The count and the launch are not atomic across processes, so the total can pass the cap by the number of launchers that counted at once. Safe with the recommended cap of 9; a cap close to 19 can reach 20 (section 2).
- **A third manager may wait with no worker** (0003). The per-manager worker cap reserves a slot for one more manager, not two. If the first manager holds its full share, a third waits until the first scales down. This limits parallelism, not correctness.
- **The 10 MB limit does not bound the OCR time** (0013). A file just under 10 MB with a lot of detail (noise is the worst case) took 3.9 minutes of OCR and 730 MB on the student's computer with 24 CPUs. On a `t3.small` it gave no result in 12 minutes, most probably passing the 5 minutes per message and returning to the queue; not proven, since that run left no log. After three such attempts it ends as "failed after 3 attempts". An image of 25 million pixels, by contrast, takes about 1 to 10 seconds (`docs/experiments/ec2-measurement.md`).
- **The size limits were measured on the student's computer**, not on the worker's instance type (0013).
- **A momentary DNS failure becomes an error in the output**, since "host not found" is a permanent error (0013).
- **The worker formula ignores boot time**, so a small task can launch workers that never work (0003; section 5.8; `docs/improvements.md`).
- **A crashed client is not resumed**; it is run again as a new task, and the cleanup script removes what it left (0020).
- **The client has no timeout.** A task whose message failed to decode and was deleted never finishes, and its client waits forever. Such a message means a bug, or components of different versions, which running the cleanup script between versions prevents (0008, 0012). A timeout proportional to the input file is a possible improvement (`docs/improvements.md`).
- **The work of a crashed manager is redone** from the start by the next manager (0008).
- **A client joining a manager uses that manager's n**, not its own (0004).
- **The client's clock matters.** A computer clock off by more than about 90 seconds misjudges managers: too far ahead, every manager looks dead and the client launches another; too far behind, a dead manager looks live until the safety net (0002).
- **Tags are a hint.** A tag update is not immediately visible to everyone; this was not checked (0002, `docs/open-questions.md`).
- **`LaunchTime` has a precision of one second**, so a `terminate` sent up to a second before a manager's launch may count as sent after it. Accepted, since the tags shut every manager down anyway (0022).
- **Logs:** a log that fails to upload is lost, and an instance terminated from outside keeps its log only up to its last 30 seconds. A process that hangs without exiting keeps its instance until the cleanup script (0024).
- **Unlimited credit mode costs more** if a busy worker is left running: about four times the price of the instance per hour (0024).
- **After the cleanup script, wait a minute** before the next client (0008).
- **An input path with characters Windows does not allow** throws an uncaught exception in the client instead of an argument error (`docs/open-questions.md`).
- **Not shown on EC2** (`docs/experiments/ec2-lifecycle.md`): a worker detecting a stale heartbeat while its manager's instance is still alive (tested on the fakes); a manager crash before it received its task; a task that completes during a shutdown (tested on the fakes); and whether a crashed manager's task returned exactly when its visibility timeout ended (a hypothesis consistent with the 55 seconds measured).
