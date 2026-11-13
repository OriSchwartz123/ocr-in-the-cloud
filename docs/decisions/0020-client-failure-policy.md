# 0020 — The client's failure policy

- Status: accepted

## Context

- The client runs for a long time and talks to SQS and S3 over the network, with credentials that last four hours (0009). The decisions so far cover what a component does with a message it cannot decode (0012), with a worker's error (0007) and with a text it cannot read (0018). They do not say what the client does when its own work fails: building the HTML (0007 only says that the done message is not deleted until the HTML is built), a network call that fails, credentials that expire, or a client that crashed.
- The command line of the assignment is fixed: `inputFileName outputFileName manager-clients-n worker-files-n [terminate]` (assignment p. 3). Raised in the design of `local-app-local` and in the review of `sqs-s3-plumbing`.

## Decision

### Resuming after a crash

- A client that crashed cannot be resumed. It is run again, as a new task with a new task ID, and the cleanup script deletes what the crashed run left (0008).
- Resuming is listed in `docs/improvements.md`.

### When building the HTML fails

- The done message, the response queue and the task folder are not deleted. They stay for debugging.
- If `terminate` was given, the client still sends the `terminate` message and tags the managers (shutdown steps 7 and 8 of the client). The user asked for the shutdown, and a failure of the HTML must not leave managers running.
- The client exits with status 1 and prints a message that says what failed and what it left in AWS: the response queue, the task folder `tasks/<task ID>/` and the done message in the queue.
- A `SummaryException` (the summary file is broken, a bug in the manager) and an `IOException` (the HTML could not be written, or a file could not be read) get different messages and the same exit status 1.
- No output file is written, and an existing output file is unchanged (0018, 0019).

### Retries

- The client does not write retry loops of its own. It relies on the retry strategy of the AWS SDK: `RetryMode.STANDARD`, with its default number of attempts, three in total (one attempt and two retries), and no override of the number. It is set explicitly when each client (SQS, S3, EC2) is created, so that the behavior does not depend on a default that is different in another SDK version. The documented default of SDK for Java 2.x, when nothing is set, is the legacy strategy with four attempts in total.
- After the SDK has given up:
  - Reading a text from S3 for the HTML: the line becomes `text unreadable` (0018), and the build goes on.
  - The loop that waits for the done message: the client logs the failure, waits 20 seconds, and goes on to the next round of the loop. 20 seconds is the length of the long polling.
  - Any other step: the client stops, prints a message that says which step failed and what it left in AWS, and exits with status 1.

### Credentials that expired

- The client recognizes the error of expired credentials, prints that the credentials have expired and that a new session has to be started and the client run again, and exits with status 1. It does not retry, and in the waiting loop it does not go on to the next round.
- The cleanup of what the client left is the work of the cleanup script (0008).

## Why

### Resuming after a crash

- The client has no way to be told which task to continue: the command line is fixed, and a new run generates a new task ID (0005). A client that tried to find "its" task would have to guess, or keep a state file that the assignment does not mention.
- The shared input queue, the manager's recovery (0008) and the cleanup script already handle the leftovers of a client that crashed: a task whose client is gone finishes in the system, and its files are deleted by the script.

### When building the HTML fails

- Keeping everything lets a person see the summary file, the texts and the done message of a failed run. Deleting them first would remove exactly the evidence that is needed to find the bug.
- A failure here is a bug or a full disk, not an everyday case, so a few leftovers in a lab account are a small cost, and the cleanup script removes them (0008).
- `terminate` is an instruction about the system, not about this run's output.
- Two messages and one status: a person reads the message, a script reads the status, and the status of a failure is the same whatever failed.

### Retries

- The SDK already retries throttling and transient errors with a backoff. Our own loop would be more code to write, explain and test, and it would retry on top of the SDK's retries.
- `standard` is the strategy that the documentation of the SDK recommends; `legacy`, the default, is described there as deprecated. Setting it explicitly makes the number of attempts a thing we can state in the README and not an accident of a default.
- Three attempts are enough, because above the SDK there is already a retry: the loop that waits for the done message tries again in the next round, and a message that is not deleted returns to its queue after the visibility timeout (0007). A higher number would only make one failed call last longer.
- A text that cannot be read after the SDK's attempts is the same case as a text that cannot be read for any other reason (0018): one line fails, and the rest of the output is not harmed.
- The waiting loop already repeats by design; one failed round is not a reason to give up a task that may be nearly finished.
- The 20 seconds between rounds: without a network, a receive fails at once, and the loop would turn without a pause and fill the log. 20 seconds is the length of a long-polling call, so a failed round takes as long as a round that finds nothing, and the rate of calls and of log lines is the same in both. It does not conflict with 0008: that decision is about how long the client waits in all, which has no fixed limit, and not about the pace between rounds.

### Credentials that expired

- Retrying cannot help: no retry will succeed until a new session is started.
- The user needs to know why the client stopped, and what to do. A general network error message would send them looking in the wrong place.

## Options considered and rejected

### Resuming after a crash

- An optional argument that names the task to continue, or a state file: changes the command line of the assignment, or adds a file that no other part of the design has.

### When building the HTML fails

- Deleting the response queue and the task folder, as after a success: a clean account, but the evidence is gone.
- Deleting the response queue and leaving the task folder: the done message would be lost with the queue, and the summary file alone is not enough to see what happened to the message.
- Not sending `terminate` after a failure: leaves managers running that the user asked to shut down.
- Different exit statuses for the two exceptions: no one is going to read the difference, and the message says it.

### Retries

- A next round at once, with no pause: with no network every round fails immediately, and the loop runs without a break and fills the log.
- A pause that grows with every failure: more code for a case that the 20 seconds already covers.
- Our own retry loop around every call: more code, and it multiplies with the SDK's retries.
- `legacy`, the SDK's default when nothing is set: described in the documentation as deprecated in favor of `standard`.
- A higher number of attempts than the default of `standard`: the SDK's retries sit under two retries of ours (the next round, the visibility timeout), so more attempts would only make a call that fails last longer.
- No retries (maximum attempts of 1): a single dropped connection would turn a line into `text unreadable` or stop a client that has been waiting for hours.
- Retrying the whole HTML build: the build reads every text once; a failure of one text is already handled per line.

### Credentials that expired

- Retrying with the same credentials: cannot succeed.
- Reading new credentials from the file on every failure and carrying on: the standard credentials file may have been updated, but this is a path that depends on how the user refreshes it and that cannot be tested locally; the user is told what to do instead.

## Consequences

- The retry strategy of every client is a line in its creation code, and the README can state its value: standard, three attempts. The policy that a client really uses is checked in the first run against SDK 2.57.0 (the roadmap, `sqs-s3-plumbing`).
- The waiting loop has no end of its own: with a failure that persists (for example, the network is down), it logs one failure every 20 seconds and keeps going until the network returns or the user stops it. This follows 0008 (no fixed timeout at the client); the timeout proportional to the input is in `docs/improvements.md`.
- After a failed HTML build the account holds a queue, a task folder and a done message that only the cleanup script, or the user, removes.
- The error code that SQS and S3 return for expired credentials has to be verified against the real services in `sqs-s3-plumbing` (`docs/open-questions.md`, "Verify in the lab or in the documentation").
