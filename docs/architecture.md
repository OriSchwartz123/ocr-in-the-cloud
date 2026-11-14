# Architecture

Built only from the decisions in `docs/decisions/`. Terms follow `docs/glossary.md`. Queues and messages are listed in `docs/message-protocol.md`.

## Part 1 — Components and responsibilities

### Local application (client)

Startup:
1. Checks its arguments before any call to AWS, including the output file: `outputFileName` is not empty, its folder exists (the client does not create it), it is not an existing folder, and it is not the same file as `inputFileName`. Why: a mistake in the output path would otherwise be found only at the end, after the whole task has run. Then gets its permissions from the standard AWS credentials file on the computer, and checks once, before its first call to AWS, that the file has credentials for the profile (`default`, or the one named by `AWS_PROFILE`). If there are none, it prints which profile, says to copy them from AWS Details, and exits with status 1, without a call to AWS and without trying `terminate`. The check does not find credentials that have expired; the first call does. (0009, 0019, 0020)
2. Generates a UUID, used for the task ID and for the name of its response queue. (0005)
3. Creates the bucket and the shared input queue if they do not exist. Why: this way the client can send its task even before a manager has started up. (0001, 0006)
4. Uploads the input file to the key `tasks/<task ID>/input.txt` in the bucket. The local file name is not in the key; the client logs it. (0006)
5. Creates its response queue. Why: its queue URL goes inside the new task message. (0001, 0005)
6. Reads the managers' tags once, to check whether there is an available manager: its instance is `pending` or `running`, its status is `active` or `starting`, its heartbeat time is within the last 90 seconds of the client's clock (3 minutes for a manager that is still `starting`, or ahead of the clock), and it has free capacity (clients below capacity). If there is one, it does not launch a manager. Why one read: the client does not wait at startup to see the heartbeat change; the price is a comparison of two synchronized clocks, with a large margin. (0002)
7. If there is no available manager, uploads `manager.jar` and `worker.jar` from the folder of its own JAR (`dist/`) to `jars/` in the bucket, each only if it is missing there or differs by size and ETag. Why: the instances download the JARs from there on every startup, and no manual step is left to remember. (0009)
8. Launches a manager through the one launcher, which first counts the system's instances in EC2 in every state but `terminated`, and refuses at the global instance cap. The request has `LabInstanceProfile`, shutdown from inside set to terminate, standard credit mode for a t3 type, user-data with this client's settings, manager-clients-n and worker-files-n, and the tags `starting`, a heartbeat of the launch time, the capacity, and 1 client, in the request itself. Why the tags: a second client that reads them while the manager boots sees a manager with the room of the first client, and does not launch another one. Why the count: excess instances are launched and only then shut down, and 20 instances deactivate the account. (0002, 0003, 0004, 0008, 0009, 0024)
9. If the cap is full, or the launch fails, it does not send the task: it deletes its task folder and its response queue, reports that the system is full, or that the launch failed, and that it should be tried again later, sends `terminate` if it was given, and exits with status 1. A missing permission (`UnauthorizedOperation`) stops it like a refusal of SQS or S3. (0003, 0020)
10. Sends the new task message to the shared input queue. (0001, 0005)

Waiting:
1. Receives from its response queue, with long polling of 20 seconds. A done message of another task is logged and deleted, and the client goes on waiting. If the response queue no longer exists, the client stops with a message and status 1. (0007, 0012, 0020)
2. (Not built yet: `scaling-and-lifecycle`.) From time to time, checks that there is at least one live manager, and if there is none, launches one, subject to the cap. Why: after `terminate`, or if all the managers crashed, a task could get stuck in the shared input queue with no manager to receive it. (0008)

Shutdown:
1. Receives the done message, and does not delete it yet. (0007)
2. If the done message carries an error instead of a summary file (the manager could not read the input file), prints the error, writes no output, deletes the done message, its response queue and its task folder, sends `terminate` if it was given, and exits with status 1. Why clean up: unlike a failed HTML build, there is nothing to debug. (0005, 0020)
   Otherwise, downloads the summary file from the location in the done message. A summary file that does not exist, or is not valid UTF-8, is a broken summary file: the message names the bucket and the key, and no output is written. (0006, 0018, 0020)
3. Reads and checks the whole summary file before anything is written; if it is unusable (an invalid line, or line numbers that repeat or decrease), stops with an error that names the line of the file, and writes no output. Then reads the texts one at a time and builds the HTML in the format of `samples/output-example.html`, in UTF-8, escaping every text: a successful line is the image and its text, with the line breaks at the end of the text removed and every other line break shown as `<br>`; a failed line is the image link and the short description of the exception, without an image; a text that does not exist is shown as `text missing`, and a text that cannot be read, including invalid UTF-8, as `text unreadable`, and the rest of the output is written as usual. The HTML is written to a temporary file in the folder of `outputFileName` and renamed when it is complete, replacing an existing file. Why escaping: OCR text can contain characters that break HTML. Why a temporary file: a crash never leaves a half-written output. (0006, 0017, 0018, 0019)
4. Deletes the done message. Why only now: delete only after processing, the same principle as at the worker and the manager. (0007)
   - If building the HTML fails (steps 2 and 3), steps 4 to 6 are not done: the done message, the response queue and the task folder stay for debugging. Steps 7 and 8 are done if `terminate` was given. The client prints what failed and what it left in AWS, with a different message for a broken summary file and for a file that could not be written, and exits with status 1. (0007, 0020)
5. Deletes its response queue. (0001, 0007)
6. Deletes its task folder from S3. (0006)
7. If `terminate` was given, sends a `terminate` message, whose client ID is the task ID, to the shared input queue at the end of the run, whatever failed before, except after expired credentials. If the run failed before the client had the URL of the shared input queue, it looks the URL up by the queue's name and never creates the queue; if the queue does not exist, `terminate` is not sent and the log says why. (0005, 0008, 0020)
8. (Not built yet: `scaling-and-lifecycle`.) If `terminate` was given, tags all manager instances as "marked for shutdown". The client is the only component that writes to this tag key. Why: with a shared input queue, the message reaches only one manager; tags reach every manager. (0008)

Failures:
- A call to SQS, S3 or EC2 that fails is retried by the retry strategy of the SDK, `RetryMode.STANDARD` with three attempts in total, set explicitly when the client of the SDK is created, and not by loops of our own. After the SDK has given up: a text that cannot be read from S3 becomes `text unreadable`; the loop that waits for the done message waits 20 seconds and goes on to the next round; any other step stops the client with a message and exit status 1. (0020)
- Credentials that have expired: the client prints that they have expired and that a new session has to be started and the client run again, and that `terminate` was not sent if it was given, and exits with status 1, without a retry and without any further call. (0020)
- A permanent access failure (a missing permission, an access key that AWS does not know) stops the client the same way, with a message that says that AWS refused the credentials or the permissions and that a retry would not change it: such an error does not change in the next round, as a permanent error at the worker (0013). (0020)
- Every failure message says what failed and why, and lists what the client left in AWS (its response queue, its task folder and the done message, as far as they were created and not yet deleted). The shared bucket and the shared input queue are never listed. If the output file was written and a step of the cleanup failed, the message says so and the file stays. (0020)
- A client that crashed is not resumed; it is run again as a new task. (0020)

Does not:
- Track the progress of a specific manager; recovery happens through SQS (0008).
- Use a fixed timeout while waiting (0008).
- Retry automatically when the system is full or a launch failed; it reports and exits (0003).
- Read tags for anything other than the decision to launch a manager (0002).

### Manager

Startup:
1. User-data downloads the manager JAR from the `jars` folder in S3. (0006, 0009)
2. Reads its arguments: the six settings, `credentials`, and `manager.clients.n` and `worker.files.n`, the values of the client that launched it, and `environment` (`ec2` by default, `local` for a run on a computer). Checks its one source of credentials once, before its first call. (0004, 0009)
2a. On EC2 (the default `environment`), reads its instance ID from the instance metadata service (IMDSv2) and the `LaunchTime` of its instance from EC2, once. A failure here ends it with status 1 before it creates anything. With `environment=local` (a run on the student's computer, the argument that only the manager knows) none of the steps that use EC2 runs, no call is made to EC2 or to the metadata service, and the launch time is the start of the process. (0022, 0009)
3. Generates its manager ID, a UUID, and creates its worker queue `dsp-ocr-worker-<manager ID>` and results queue `dsp-ocr-results-<manager ID>`. Why before launching workers: the workers receive the queue URLs when they are launched. (0001)
4. Threads: an input thread and a results thread that only receive, and hand the work to a pool keyed by the task ID, so the work of one task runs in sequence and different tasks run in parallel; one scheduler thread that extends the task messages. Why: a large file of one client never blocks the others, and exactly one thread sees that a task is complete, so one summary file and one done message are sent. (0022)
5. Tags its own instance, in one call, after its queues exist (on EC2 only): its manager ID, the number of clients (0 at this point), the capacity (manager-clients-n), status active and the heartbeat timestamp, which overwrites what the client set when it launched the instance as `starting` with 1 client. It writes only these five keys and never the "marked for shutdown" key. After this, the number of clients is written again whenever a task becomes active or ends, and with every heartbeat. A failed write at startup ends it with status 1 and deletes its two queues. (0002, 0008)
6. Starts the heartbeat thread (on EC2 only), which every 30 seconds writes the time of the manager's own clock, with the current number of clients, in one call. Why a dedicated thread: a slow manager must not look dead. A round that fails is logged and the next round runs; a failure that will not change (expired credentials, `UnauthorizedOperation`) ends the manager with status 1. (Not built yet: `scaling-and-lifecycle`: the check of the "marked for shutdown" tag in the same round. Why that check: a `terminate` message reaches only one manager, and the tag reaches every manager.) (0002, 0008, 0022)
6a. Starts the scaling thread (on EC2 only), which runs steps 5–7 of the main loop every 30 seconds, and also at once when a job has sent the image tasks of a new task. One thread, so two computations never run together and never launch for the same free slot. (0003)

Main loop:
1. Receives a task from the shared input queue, with long polling of 20 seconds, only when it has free capacity. Why: this way the manager-clients-n limit is maintained by itself — a full manager simply does not receive. (0001, 0007)
2. Keeps the task message invisible, and extends its visibility timeout every 20 seconds until it deletes it. Why: if the manager crashes, the extension stops and the task returns to the shared input queue for another manager. (0001, 0007, 0008)
3. Downloads the input file from S3. If its key does not exist, ends the task at once with a done message that carries an error and no summary file; if the read fails and may succeed later, releases the task message, and after 3 receives ends the task with an error the same way. Why: otherwise the client of such a task would wait forever. (0005, 0006, 0022)
4. Sends one image task per link of the input file to its worker queue, one `SendMessage` each: type, task ID, line number, link. The line number of a link is its line in the file; a blank line (empty, or only spaces and tabs) is skipped; `\r` and the empty text after the last line break are not lines; each line is decoded as strict UTF-8, and a line with invalid bytes gets an error line from the manager instead of an image task. The rule is one function in the shared module, which the client also uses to reject an input file with no links at startup. (0005, 0022, 0023)
5. Counts all of the system's instances in EC2, in every state but `terminated`: a stopped instance holds its place. Why: excess instances are launched and only then shut down, and 20 instances deactivate the account. The steps 5–7 run in the scaling thread (step 6a of the startup), not in the thread of a task. (0003)
6. Computes m = ceil(messages in its worker queue / n), counting waiting and in-flight messages of all its tasks, and target = min(m, per-manager worker cap, k + free slots under the global instance cap), where k is its own workers, found by its manager ID, in every state but `terminated`. (0003)
7. Launches target − k workers, one request each, with `LabInstanceProfile`, with shutdown from inside set to terminate, and with the queue URLs. If launching fails, logs it and continues with the workers it has; the next round tries again. A failure that will not change ends the manager with status 1. (0001, 0003, 0008, 0009, 0022)
8. Receives each OCR result, records it by task ID and line number, and only then deletes it. A duplicate result only updates the same line. Why: deleting before recording and then crashing loses the result, and the task will not finish. (0005, 0007)
9. In the periodic check (every 30 seconds), repeats steps 5–7, and retries a worker launch that failed. (Not built yet: `scaling-and-lifecycle`.) If more workers are running than required over a sustained period, shuts down one worker, leaving a small margin. Why hysteresis: saves money without shutting down and launching workers over and over. (0003)
10. When there is a result for every line of a task, writes the summary file to `tasks/<task ID>/summary.jsonl`: one JSON line per image, sorted by line number, with the S3 location of the text or the error description. Why S3 locations and not the texts: the manager does not download any text, and does not do more than it needs to. (0005, 0006)
11. Sends the done message to the client's response queue. (0001, 0005)
12. If sending the done message fails because the response queue no longer exists, ignores the error and does not crash. Why: a task can reach two managers because of at-least-once delivery; the client has already received a done message from the first manager and deleted its response queue. (0001)
13. In that case, also deletes the task folder in S3. Why: the response queue is deleted only when the client has finished successfully or when the cleanup script has run, so no one will read the files; without this, the folder that this manager's workers created again after the client deleted it would be left orphaned. (0006)
14. Only then deletes the task message from the shared input queue. Why: if it crashes before sending the done message, the task returns to the queue and is not lost. (0001, 0007)
15. If it receives a `terminate` message that was sent before its instance was launched, deletes it and ignores it. The comparison is between the send time of the message in SQS and the launch time of the instance in EC2, both by the AWS clock. The launch time comes from one interface: on EC2 it is the `LaunchTime` of the manager's instance, read once at startup; on a local computer it is the start of the manager process, by the computer's clock. Why: after `terminate` all the managers shut down because of the tag, and the message may remain in the shared input queue; without this rule a manager launched later would shut itself down immediately. (0008, 0022)

Shutdown — there are two kinds: because of `terminate`, and because of no clients.

What triggers it:
- Shutdown because of `terminate`:
  1. "Marked for shutdown" in its tag, which it sees in the heartbeat check. (0008)
  2. A `terminate` message that was sent after its instance was launched. It deletes the message after it has started the shutdown. Why: so that the message does not return to the shared input queue. (0008)
- Shutdown because of no clients:
  3. It has had no clients over a sustained period. (0008)

The procedure, the same for all three triggers:
1. Marks "shutting-down" in its tag. (0002, 0008)
2. Stops receiving from the shared input queue. Why: a task it does not receive stays in the queue for another manager, so no task is lost. (0008)
3. Finishes the tasks it has already received, in the order of the assignment (assignment p. 2). In a shutdown because of no clients there are no such tasks, so steps 3.1 and 3.3 are empty. (0008)
   1. Waits until all the results of the tasks it has received have arrived. (0008)
   2. Terminates its workers. Why before the summary: after all the results have arrived the workers are no longer needed, and the summary and the sending are work of the manager alone, so the workers do not run for nothing. (0008)
   3. Builds the summary files and sends the done messages. (0006, 0008)
4. Deletes its worker queue and results queue. (0001, 0008)
5. Terminates itself; shutdown from inside terminates the instance and does not only stop it. (0008)

After the shutdown: tasks that are still in the shared input queue wait there. If no live manager is left, the safety net of their clients launches a new manager. (0008)

Does not:
- Download any text (0006).
- Produce HTML (0006).
- Launch managers (0002).
- Delete the clients' response queues (0008).
- Write to the "marked for shutdown" tag key; only the client writes to it (0008).
- Choose n per task; it uses the n of the client that launched it (0004).

### Worker

Startup:
1. User-data downloads the worker JAR from S3. (0009)
2. Gets the queue URLs of its manager's worker queue and results queue as the arguments `queue.worker` and `queue.results`, which it receives when it is launched. It belongs to that one manager. Why: this way no message needs a return queue URL. (0001, 0011)
3. Reads its other arguments: the six shared settings; `ocr.tessdata=<folder>`, the folder of `eng.traineddata`, which only the worker knows (a Linux path in the cloud, a Windows path is allowed locally); and `credentials`, the one source of its credentials, the instance profile by default or the credentials file for a local run. Checks that the file is there, then asks its source for credentials once, then initializes its 2 OCR engines; if any of these fails, prints an error and exits with a non-zero status. Why: a broken installation or setup is found once at startup, not as an error on every image. (0009, 0010, 0014, 0021)
4. Starts 2 identical processing threads, each with its own OCR engine and its own main loop below, and one scheduler thread that extends the visibility timeouts. Why: a slow download stalls only its own thread. (0021)

Main loop:
1. Receives an image task from its manager's worker queue, with long polling of 20 seconds, and requests the receive count. (0001, 0007)
2. If the receive count is greater than 3, sends a "failed after 3 attempts" error result without processing, deletes the message, and continues to the next message. Why: an image that crashes the process would otherwise kill workers one after another, and the task would never finish. (0007)
3. Checks the image size before OCR. (0007)
4. Extends the visibility timeout every 20 seconds while it processes the message, through the shared scheduler thread, for at most 5 minutes. Why: a short base time detects a dead worker quickly, and the extension keeps long OCR work from being released by mistake; the limit makes a hung image return to the queue, so that the task still finishes. (0007, 0021)
5. Runs OCR, catching out-of-memory errors as well as exceptions. (0007)
6. On a permanent error (the list is in 0013; for example, a link that does not exist or a file that is not an image), sends an error result with a short description, deletes the message, and continues to the next message. Why delete: an error result without deleting would let a later successful retry arrive after the manager has already recorded the line and sent the summary file. (0007)
7. On a transient error (the list is in 0013; for example, a timeout or a server error), or an exception that is on neither list, does not send a result and does not delete the message; releases it immediately by setting its visibility timeout to 0, and continues to the next message. After 3 receives, step 2 sends the final error result. Why: a transient failure gets another chance instead of becoming an error in the output. (0007)
8. Uploads the extracted text to `tasks/<task ID>/texts/<line number>.txt`, as UTF-8. (0006)
9. Sends an OCR result with the S3 location of the text to its manager's results queue. (0005, 0006)
10. Only then deletes the image task message. Why: a crash between sending and deleting creates only a duplicate result, which is harmless; deleting first and then crashing loses the result. (0007)
11. In parallel with the steps above, watches its manager's heartbeat. (0002, 0008)
12. A call to SQS or S3 that fails after the SDK's retries: if it may succeed later, logs it and goes on (after a failed receive, waits 20 seconds; after a failed upload or send, releases the message); an error of a receipt handle is an expected race and is only logged. A missing queue, expired credentials or a permanent access failure stop the worker with status 1. (0021)

Shutdown:
1. If it discovers that its manager's heartbeat is dead, deletes that manager's worker queue and results queue, and nothing in S3. An error on deleting a queue that has already been deleted is ignored. Why nothing in S3: another manager reprocesses the task with the same task ID and in the same folder, and the texts are overwritten by line number; deleting would race with the new manager and could delete the input file or texts it has already written. (0008)
2. Then terminates itself immediately, without finishing its current work. Why: the task returns to the shared input queue and is reprocessed by another manager with workers of its own, and a result sent to the queue of a dead manager would not be read. (0008)
3. Otherwise, it runs until its manager terminates it, on scale-down or when the manager shuts down. (0003, 0008)

Does not:
- Put the extracted text inside a message (0006).
- Need a return queue URL in each message (0001).
- Finish its current work when its manager is dead (0008).
- Delete anything from S3 (0008).

### Cleanup script

Does:
- Runs at the end of every session: terminates all instances with the system's tags, and deletes the system's queues and files (0008).
- Is the only component that deletes the shared input queue (0001).
- Deletes orphaned response queues by name prefix, and whatever remains in the bucket (0001, 0006).

### Shared module (`common`)

- Holds the message classes used by all components (0005, 0009).
- Messages: the sealed interface `Message` and the records `NewTask`, `ImageTask`, `OcrResult`, `Done`, `Terminate`, with `S3Location`; `MessageCodec` encodes and decodes them as JSON (0005, 0011); `DecodeFailure` builds the log line for a message that fails to decode (0012).
- Settings: the record `Settings` (six non-secret settings, validated on creation, with the per-manager worker cap derived from the global instance cap, 0003) and `SettingsLoader`, which reads them from a file (local application) or from `key=value` arguments (manager and worker) and turns them back into arguments (0011).
- Not shared: `ocr.tessdata` is not one of the six settings and not a key of `config/app.properties`; only the worker parses it (`WorkerArguments`), and the manager and the local application reject it as an unknown key (0014).

## Part 2 — Full run of one client, step by step

1. The user runs the local application (`yourjar.jar`) with `inputFileName outputFileName manager-clients-n worker-files-n [terminate]`. The SDK reads the credentials from the standard AWS credentials file on the computer. (0009)
2. The client generates a UUID, which becomes its task ID and the base of its response queue name. (0005)
3. The client creates the bucket if it does not exist, and the shared input queue if it does not exist. (0001, 0006)
4. The client uploads the input file to `tasks/<task ID>/` in the bucket. (0006)
5. The client creates its response queue. (0001)
6. The client reads the managers' tags once. There is no manager that is available (running or starting, with a live heartbeat and with free capacity), so it decides to launch one. (0002)
7. The client uploads the JARs to `jars/` if they are missing or different, then counts the system's instances in EC2. If the cap is full and there is no available manager, it deletes its folder and its response queue, reports that the system is full and exits. (0003, 0009, 0020)
8. The client launches the manager, with `LabInstanceProfile` and with shutdown from inside set to terminate, marked `starting` with 1 client. The manager's worker-files-n and manager-clients-n are those of this client. If launching fails, it deletes what it created, reports that the launch failed and that it should be tried again later, and exits. (0002, 0003, 0004, 0008, 0009, 0020)
9. The client sends a new task message to the shared input queue. Because the client created the queue, the task can be sent even before the manager has started up. (0001, 0005)
10. The manager starts up: user-data downloads the manager JAR from the `jars` folder in S3. (0006, 0009)
11. The manager creates its worker queue and results queue, tags its instance, and starts the heartbeat thread, which updates the timestamp every 30 seconds. (0001, 0002)
12. The manager receives the task from the shared input queue (long polling of 20 seconds), keeps the message invisible and extends it every 20 seconds. (0001, 0007)
13. The manager sends one image task per line of the input file to its worker queue: type, task ID, line number, link. (0005)
14. The manager counts the system's running instances in EC2, computes m = ceil(messages in its worker queue / n), counting waiting and in-flight messages, and target = min(m, per-manager worker cap, k + free slots under the global instance cap), and launches target − k workers. Each worker receives the queue URLs when it is launched. (0001, 0003)
15. Each worker starts up: user-data downloads the worker JAR from S3. (0009)
16. A worker receives an image task (long polling of 20 seconds) and checks the receive count. If it is greater than 3, it sends a "failed after 3 attempts" error result and deletes the message. (0007)
17. Otherwise, the worker checks the image size and runs OCR, extending the visibility timeout every 20 seconds. On a permanent error, it sends an error result with a short description, deletes the message, and continues to the next message. On a transient error, it does not send a result and does not delete the message, but releases it immediately by setting its visibility timeout to 0; after 3 receives, step 16 sends the final error result. (0007)
18. The worker uploads the extracted text to `tasks/<task ID>/texts/` (one file per line), sends an OCR result to the results queue, and only then deletes the image task message. (0005, 0006, 0007)
19. In parallel, each worker watches its manager's heartbeat; if it is dead, the worker deletes the manager's queues, deletes nothing in S3, and terminates itself. (0008)
20. The manager receives each OCR result, records it by line number, and only then deletes it. A duplicate result only updates the same line. (0005, 0007)
21. In the periodic check, the manager recomputes the number of workers; if more workers are running than required over a sustained period, it shuts down one worker. If launching a worker failed, it retries here. (0003)
22. When there is a result for every line, the manager writes the summary file to `tasks/<task ID>/`: one JSON line per image, sorted by line number, with the S3 location of the text or the error description. (0005, 0006)
23. The manager sends a done message to the client's response queue, and only then deletes the task message from the shared input queue. (0001, 0005, 0007)
24. Meanwhile the client has been waiting on its response queue, checking from time to time that there is at least one live manager. It now receives the done message, and does not delete it yet. (0007, 0008)
25. The client downloads the summary file and reads and checks all of it before writing anything. Then it reads the texts one at a time and builds the HTML in the format of `samples/output-example.html`, in UTF-8, escaping every text. The line of an image that failed is the image link and a short description of the exception, without an image; a missing text is shown as `text missing`, and a text that cannot be read as `text unreadable`. The HTML is written to a temporary file and renamed to `outputFileName`. (0006, 0017, 0018, 0019)
26. Only after it has downloaded the summary file and built the HTML, the client deletes the done message, and only then deletes its response queue. It also deletes its task folder from S3. (0001, 0006, 0007)
27. If `terminate` was given, the client sends a `terminate` message and tags all manager instances as "marked for shutdown". (0008)
28. The manager shuts down: because of no clients, when it has had no clients over a sustained period; or because of `terminate`, when it sees "marked for shutdown" in its tag or receives a `terminate` message that was sent after its instance was launched (that message it deletes after it has started the shutdown). In both kinds the procedure is the same: it marks "shutting-down" in its tag, stops receiving from the input queue, waits until all the results of the tasks it has already received have arrived, terminates its workers, builds the summary files and sends the done messages (in a shutdown because of no clients there are no such tasks, so there is nothing to wait for, build or send), deletes its worker queue and results queue, and terminates itself. A manager that receives a `terminate` message that was sent before its instance was launched deletes the message and ignores it; the comparison is between the send time of the message in SQS and the launch time of the instance in EC2, both by the AWS clock. (0008)
29. At the end of the session, the cleanup script terminates any instance with the system's tags and deletes the system's queues and files, including the shared input queue. (0001, 0008)

## Part 3 — What changes with two clients in parallel

- Each client has its own UUID, task ID, response queue and task folder in S3, so the two never read each other's responses or files. (0001, 0005, 0006)
- The second client reads the tags. If the first manager is running or starting, not shutting down, has a live heartbeat and has free capacity, the second client does not launch a manager; it only sends its task to the shared input queue. A manager that the first client just launched is `starting` with 1 client, so with manager-clients-n of 2 the second client joins it, and with 1 it launches its own. (0002)
- A client that joins an existing manager is served according to the n of the client that launched that manager. (0004)
- If the first manager is full, the second client launches another manager, after counting the system's running instances against the global instance cap. The per-manager worker cap (cap − 3) leaves a slot for another manager and one worker of its own. (0002, 0003)
- With two managers, either one can receive a task from the shared input queue; a full manager simply does not receive. Each manager has its own worker queue, results queue and workers. (0001)
- One manager serving two tasks: it keeps both task messages invisible and extends each one every 20 seconds. Its worker queue holds image tasks of both tasks, and m counts the messages of all its tasks together. Results are matched to a task by task ID and line number. (0003, 0005, 0007)
- Because of at-least-once delivery, a task may reach two managers. After the first done message, the client deletes its response queue, so a second done message never reaches it: either it is deleted together with the queue, or sending it fails because the queue no longer exists, and that manager ignores the error, does not crash, and deletes the task folder in S3 that its workers created again. (0001, 0006)
- If one manager crashes, its task messages stop being extended, return to the shared input queue, and the other manager takes them; that manager's workers delete its queues and terminate themselves, but delete nothing in S3, because the other manager reprocesses the task in the same folder. (0008)
- If one client sends `terminate`: all managers are tagged "marked for shutdown"; each manager finishes the tasks it has received, sends their responses and terminates itself. The other client's task, if it is still in the shared input queue, is not lost: while waiting, that client's safety net finds no live manager and launches one, subject to the cap. After the shutdown, a new client can launch a new manager. The `terminate` message itself may remain in the shared input queue; a manager launched later that receives it deletes it and ignores it, because it was sent before that manager's instance was launched. (0008)
- Without `terminate`, a manager shuts down only when it has had no clients over a sustained period; while either client is still being served, its manager keeps running. (0008)
