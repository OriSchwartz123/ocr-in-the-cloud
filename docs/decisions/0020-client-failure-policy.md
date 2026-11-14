# 0020 — The client's failure policy

- Status: accepted

## Context

- The client runs for a long time and talks to SQS and S3 over the network, with credentials that last four hours (0009). The decisions so far cover what a component does with a message it cannot decode (0012), with a worker's error (0007) and with a text it cannot read (0018). They do not say what the client does when its own work fails: building the HTML (0007 only says that the done message is not deleted until the HTML is built), a network call that fails, credentials that expire, or a client that crashed.
- The command line of the assignment is fixed: `inputFileName outputFileName manager-clients-n worker-files-n [terminate]` (assignment p. 3). Raised in the design of `local-app-local` and in the review of `sqs-s3-plumbing`.

### The retry strategy of every component

- "Retries" below sets the retry strategy of the client's AWS clients. The clients of every component are created by the same code in the shared module (`sqs-s3-plumbing`), and nothing was said about those of the manager and the worker. Raised as Q4 in the `sqs-s3-plumbing` proposal.

### Expired credentials while the texts are read

- The S3 text reader turns every failure into `text unreadable`, so that one bad text does not stop the build (0018). After the credentials expire, every text that is left would become `text unreadable`, and the output would be written as if many images had failed. Raised as Q5 in the `sqs-s3-plumbing` proposal.

### `terminate` after any failure

- "When building the HTML fails" sends `terminate` after a failed HTML build. Other failures stop the client ("Retries", "Any other step"), so taken literally they did not send it: for example, a failure to delete the response queue after the HTML was written. Raised as Q6 in the `sqs-s3-plumbing` proposal.

### A response queue that no longer exists

- The waiting loop goes on after every failed round ("Retries"). If the response queue was deleted while the client waits (by the cleanup script, or by hand), every round fails, forever, and the done message can never arrive: the manager's send fails, and it deletes the task folder (0006). Raised as Q7 in the `sqs-s3-plumbing` proposal.

### A summary file that does not exist

- 0018 lists a summary file that does not exist among the summary files that cannot be used. "When building the HTML fails" gives a broken summary file and a file that could not be read different messages, and a missing summary file fits both. Raised as Q10 in the `sqs-s3-plumbing` proposal.

### A summary file that is not valid UTF-8

- 0018 decodes every text as strict UTF-8, and lists the summary files that cannot be used. Invalid bytes in the summary file are not listed. A strict decoder throws an `IOException`, which "When building the HTML fails" gives the message of a file that could not be read. Raised as Q3 in the `client-aws-wiring` proposal.

### `terminate` when the URL of the shared input queue is not known

- "`terminate` after any failure" sends `terminate` at the end whatever failed, a step at startup included. The client gets the URL of the shared input queue when it creates the queue at startup, after the bucket. If the run failed before that, it has no URL to send to. Raised as Q6 in the `client-aws-wiring` proposal.

### A permanent access failure

- "Retries" and "Credentials that expired" treat only expired credentials as a failure that the client stops on. `AccessDenied` in the waiting loop would be treated as any other failure of a round: a pause of 20 seconds and the next round, for ever, though it does not change in the next round. Found in the review of `client-aws-wiring`, when the waiting loop was examined for a path that never ends.

### A done message with an error

- The done message can carry an error description instead of the location of a summary file, when the manager could not process the task: its input file does not exist, or could not be read after 3 attempts (0005, "A task that could not be processed"; 0022, "An input file that cannot be read"). What the client does with it was not decided. Raised as Q14.3 in the `manager-core` proposal.

### A full system or a failed manager launch

- 0003 says that when the global instance cap is full and there is no available manager, the client reports that the system is full and exits, and that a failed manager launch is reported; it does not say where in the run this happens, or what is left. The client's run marks the place after the response queue is created and before the new task is sent. Raised as Q15 in the `ec2-deployment` proposal.

### EC2's code of a missing permission

- "A permanent access failure" lists the codes of SQS and S3. The client and the manager call EC2 from `ec2-deployment` on. Raised in Q18 of the `ec2-deployment` proposal.

## Decision

### Resuming after a crash

- A client that crashed cannot be resumed. It is run again, as a new task with a new task ID, and the cleanup script deletes what the crashed run left (0008).
- Resuming is listed in `docs/improvements.md`.

### When building the HTML fails

- The done message, the response queue and the task folder are not deleted. They stay for debugging.
- If `terminate` was given, the client still sends the `terminate` message and tags the managers (shutdown steps 7 and 8 of the client). The user asked for the shutdown, and a failure of the HTML must not leave managers running. This is one case of the rule in "`terminate` after any failure" below.
- The client exits with status 1 and prints a message that says what failed and what it left in AWS: the response queue, the task folder `tasks/<task ID>/` and the done message in the queue.
- A `SummaryException` (the summary file is broken, a bug in the manager) and an `IOException` (the HTML could not be written, or a file could not be read) get different messages and the same exit status 1.
- No output file is written, and an existing output file is unchanged (0018, 0019).

### Retries

- The client does not write retry loops of its own. It relies on the retry strategy of the AWS SDK: `RetryMode.STANDARD`, with its default number of attempts, three in total (one attempt and two retries), and no override of the number. It is set explicitly when each client (SQS, S3, EC2) is created, so that the behavior does not depend on a default that is different in another SDK version. The documented default of SDK for Java 2.x, when nothing is set, is the legacy strategy with four attempts in total.
- After the SDK has given up:
  - Reading a text from S3 for the HTML: the line becomes `text unreadable` (0018), and the build goes on.
  - The loop that waits for the done message: the client logs the failure, waits 20 seconds, and goes on to the next round of the loop. 20 seconds is the length of the long polling.
  - Any other step: the client stops, prints a message that says which step failed and what it left in AWS, and exits with status 1. It still sends `terminate`, by the rule in "`terminate` after any failure" below.

### Credentials that expired

- The client recognizes the error of expired credentials, prints that the credentials have expired and that a new session has to be started and the client run again, and exits with status 1. It does not retry, and in the waiting loop it does not go on to the next round.
- The cleanup of what the client left is the work of the cleanup script (0008).

### The retry strategy of every component

- The shared code that creates the AWS clients sets `RetryMode.STANDARD`, with its default number of attempts, for every component: the client, the manager and the worker.

### Expired credentials while the texts are read

- Expired credentials are the one failure that the S3 text reader does not turn into `text unreadable`. The HTML build stops, no output file is written, and the temporary file is deleted (0019).
- The client then ends as in "Credentials that expired" above, and leaves everything in AWS, as after a failed HTML build.

### `terminate` after any failure

- If `terminate` was given, the client sends it at the end of its run, whatever failed before: a step at startup, the waiting loop, the HTML build, or a step of the cleanup after the HTML. A failed step still stops the steps after it; sending `terminate` is the one thing that is still done.
- The only exception is expired credentials: then nothing more is sent.
- The rule applies once the client has its AWS clients, that is, after its arguments and settings were checked. An error in either ends the run before any call to AWS.
- If sending `terminate` fails too, that is printed as well, and the exit status stays 1.
- After a failed cleanup step, the output file that was already written stays.

### A response queue that no longer exists

- A receive that fails because the response queue no longer exists stops the waiting loop. The client prints that its response queue was deleted while it waited, and exits with status 1, without a retry. `terminate` is sent by the rule above.
- The error is recognized by the SDK's own exception for a queue that does not exist. That a receive from a deleted queue throws it is verified on AWS in `sqs-s3-plumbing`.

### A summary file that does not exist

- A summary file that is not at the location in the done message gets the message of a broken summary file, not that of a file that could not be read. The message names the bucket and the key, and says that the file does not exist.
- A summary file that exists but cannot be read, after the SDK's retries, keeps the message of a file that could not be read.

### A summary file that is not valid UTF-8

- The summary file is decoded as strict UTF-8: invalid bytes are reported, and never replaced.
- A summary file with invalid bytes gets the message of a broken summary file. The message names the bucket and the key and says that the file is not valid UTF-8, with no line of the file.

### `terminate` when the URL of the shared input queue is not known

- If `terminate` was given and the client does not have the URL of the shared input queue at the end of its run, it looks the URL up by the queue's name (`GetQueueUrl`). It does not create the queue.
- If the queue does not exist, the client does not send `terminate`. It logs that `terminate` was not sent and why: the shared input queue does not exist. The exit status stays 1.
- If looking the URL up fails for another reason, it is a failure to send `terminate`, as in "`terminate` after any failure". Expired credentials still stop everything, as there.

### A permanent access failure

- A permanent access failure is a failure to which the client's credentials or permissions give the same answer every time: an error code of a missing permission, or of an access key that AWS does not know. It stops the client like expired credentials do:
  - The client prints that AWS refused the credentials or the permissions, with the exception class, the error code and the message, and that a retry would not change it.
  - It makes no further call, does not try `terminate`, says that `terminate` was not sent if it was given, lists what it left in AWS, and exits with status 1.
  - This holds in every step, including the waiting loop and the read of a text, as for expired credentials.
- The codes are those that the documentation of AWS lists, and no other: for SQS (page "Common errors") `AccessDeniedException`, `NotAuthorized` and `InvalidClientTokenId`; for S3 (reference "Error") `AccessDenied`, `InvalidAccessKeyId` and `SignatureDoesNotMatch`. The last is the code of a wrong secret key, for example a broken copy of the credentials from AWS Details, which is the likeliest case for a real user. Expired credentials keep their own code, `ExpiredToken` (0020, "Credentials that expired"), and their own message, because the user's action is different: a new session, and not a change of permissions.

### A done message with an error

- The client prints the error description of the done message, writes no output file, deletes the done message, its response queue and its task folder, sends `terminate` if it was given ("`terminate` after any failure"), and exits with status 1. Its message lists nothing left in AWS.

### A full system or a failed manager launch

- The check for an available manager, and the launch, are made after the response queue is created and before the new task is sent.
- When the system is full, or the launch fails, the client deletes its task folder and its response queue, prints the message of 0003, sends `terminate` if it was given ("`terminate` after any failure"), and exits with status 1.

### EC2's code of a missing permission

- EC2's `UnauthorizedOperation` is a permanent access failure, in the client and in the manager, where it is a failure that will not change (0022).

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

### The retry strategy of every component

- One behavior to explain. The reasons of "Retries" hold for every component: `legacy` is deprecated, and the number of attempts can be stated in the README.

### Expired credentials while the texts are read

- A problem of one line is an error line; a problem of the whole system stops everything.
- An output full of `text unreadable` would hide the reason, and the client would fail only later, at the first deletion.

### `terminate` after any failure

- The reason of "When building the HTML fails" holds for every failure: `terminate` is an instruction about the system, and managers that are left running cost money.
- One rule, instead of a list of the failures after which it is sent.
- Expired credentials: no call can succeed until a new session is started.

### A response queue that no longer exists

- The done message can never arrive, so the next rounds cannot help. The user learns at once, instead of a log line every 20 seconds until they stop the client.

### A summary file that does not exist

- The manager sent a done message, which says that the summary file is there. A missing summary file is therefore a bug in the manager, as 0018 classes it.

### A summary file that is not valid UTF-8

- The same reason as in "A summary file that does not exist": our manager writes the summary file, so invalid bytes are a bug in the manager. The message of a file that could not be read would point to the network or the disk.
- No line number: finding it would need the summary reader to decode each line itself, which is more code for a case that only a bug produces.

### `terminate` when the URL of the shared input queue is not known

- If the shared input queue does not exist, no manager is listening to it, so the message has no receiver.
- The tag of 0008 is what reaches every manager; the message is kept only because the assignment defines it (0008).
- A shutdown action does not create infrastructure.

### A permanent access failure

- An error that will not change in the next round is permanent, and a retry only delays the answer. This is the division that the worker makes between a permanent and a transient error (0013): a permanent one ends at once, a transient one gets another chance. A missing permission and an unknown access key are permanent in that sense, as expired credentials are.
- Without it, a client with a missing permission waits for ever in the waiting loop, with one warning every 20 seconds (0008: the loop has no end of its own), and the user is not told what is wrong.
- The same stop for the three kinds keeps one rule for the client: a failure that credentials or permissions cause is one that only the user can fix, outside the client.

### A done message with an error

- Unlike a failed HTML build, there is nothing to debug on the client's side: the input file does not exist, or the cause is in the manager's log and in the error description. Cleaning up leaves nothing for the cleanup script.

### A full system or a failed manager launch

- No new task was sent, so no manager will ever read the task folder or answer to the response queue; leaving them would only give the cleanup script work. This is the same cleanup as after a done message with an error.

### EC2's code of a missing permission

- It is the code of a missing permission in EC2's list of common client errors, and it does not change in the next call, as `AccessDenied` does not in S3.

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

### The retry strategy of every component

- The strategy as an argument, given only by the client, with the manager and the worker choosing in their own changes: an argument that has one value.

### Expired credentials while the texts are read

- Turning it into `text unreadable`, like every other failure: one rule, but the output hides the reason.

### `terminate` after any failure

- Sending it only after a failed HTML build, as this decision said before: managers that the user asked to shut down stay running after any other failure.
- Trying every cleanup step even after one has failed: leaves less behind, but has the most paths to test.
- Trying to send it with expired credentials as well: the call cannot succeed.

### A response queue that no longer exists

- Going on to the next round, as for any other failure: a client that can never finish.

### A summary file that does not exist

- The message of a file that could not be read: it points to the network or the disk, not to the manager.

### A summary file that is not valid UTF-8

- The message of a file that could not be read: no code beyond the strict decoder, but it points away from the manager.
- The message of a broken summary file with the line number: more code in the summary reader.
- Replacing invalid bytes with `�`: hides the damage, as rejected for texts in 0018.

### `terminate` when the URL of the shared input queue is not known

- Creating the queue again, as at startup, only to get its URL: the call is idempotent and the message is always sent, but a shutdown action would create a queue that no manager reads, and the message would wait in it until the cleanup script.
- Not trying at all when the URL is not known: the fewest calls, but `terminate` would not be sent even when the queue exists.

### A permanent access failure

- Treating `AccessDenied` as any other failure of a round: the client waits for ever, as above.
- Stopping on every 4xx error: a code such as `SlowDown` or `ThrottlingException` can change in the next round, and the SDK's retry strategy already handles it.
- Adding `UnrecognizedClientException`: it is on neither the SQS page nor the S3 reference that were read, so it is not in the set. If a run prints it, it is added with its test, as for the code of expired credentials.
- Adding `InvalidToken`, `InvalidSecurity` and `IncompleteSignature` (S3 and SQS pages): they describe a malformed request or token, not the permissions of the account or its keys. They are treated as any other failure, and the log line has their code, so one that does turn out to be permanent can be added.

### A done message with an error

- As after a failed HTML build ("When building the HTML fails"): everything is left in AWS. The folder holds only the input file, or nothing, so there is nothing to inspect, and the cleanup script must delete it.

### A full system or a failed manager launch

- The same place, with "full" as a failed step ("A failed step stops the client"): nothing deleted, and the client lists what it left; but nothing there is useful for debugging.
- The check before the upload of the input file: nothing to delete on "full", but the new task is sent only later, so a manager that starts quickly waits for it.

## Consequences

- The retry strategy of every client is a line in its creation code, and the README can state its value: standard, three attempts. The policy that a client really uses is checked in the first run against SDK 2.57.0 (the roadmap, `sqs-s3-plumbing`).
- The waiting loop has no end of its own: with a failure that persists (for example, the network is down), it logs one failure every 20 seconds and keeps going until the network returns or the user stops it. This follows 0008 (no fixed timeout at the client); the timeout proportional to the input is in `docs/improvements.md`.
- After a failed HTML build the account holds a queue, a task folder and a done message that only the cleanup script, or the user, removes.
- The error code that SQS and S3 return for expired credentials was verified against the real services on 2026-11-14: both return `ExpiredToken` (SQS with HTTP 403, S3 with HTTP 400), as expected. The client recognizes the code and not the status. The run is in `docs/experiments/aws-environment-test.md`.

### The retry strategy of every component

- The manager's and the worker's changes do not choose a retry strategy again.

### Expired credentials while the texts are read

- One exception to the rule that the S3 text reader turns every failure into `text unreadable`, with its own test (`client-aws-wiring`).

### `terminate` after any failure

- After expired credentials, managers that the user asked to shut down may still run. The message for expired credentials says that `terminate` was not sent. The managers shut down when they have no clients (0008), when the client is run again with `terminate` after a new session, or by the cleanup script.
- Sending the message is implemented in `client-aws-wiring`, and tagging the managers in `scaling-and-lifecycle` (item 10 of `docs/roadmap.md`): the tag is part of the manager's lifecycle (0008), which the client writes and the manager reads in its heartbeat thread.

### A response queue that no longer exists

- One more error to recognize, verified on AWS like expired credentials.

### A summary file that does not exist

- It is one of the two messages of a broken summary file that name no line of the file; the other is in "A summary file that is not valid UTF-8".

### A summary file that is not valid UTF-8

- A second message of a broken summary file that names no line of the file, beside "A summary file that does not exist".

### `terminate` when the URL of the shared input queue is not known

- One more SQS call in the shared code: looking a queue URL up by its name, with its own local test and a check against AWS of what it throws for a queue that does not exist (`client-aws-wiring`).

### A permanent access failure

- `AwsErrors.isPermanentAccessFailure` and its set of codes, in the shared code; the client treats it like `isExpiredCredentials` in every step (`client-aws-wiring`).
- S3 answers `AccessDenied`, and not `NoSuchKey`, for a key that does not exist when the caller has no permission to list the bucket. Checked on AWS with the permissions of the lab (`StorageAwsTest`, `aKeyThatDoesNotExistGivesEmptyAndNotAccessDenied`, 2026-11-14): a key that does not exist in the test's bucket gives an empty result, so `text missing` and a missing summary file are recognized. The check runs from the computer with the credentials file; the instances use `LabInstanceProfile`, and the same test is not run with it (`ec2-deployment`).
- A real error code of SQS or S3 that is not in the set is treated as any other failure: in the waiting loop, a pause and the next round, with the code in the log line, so it can be seen and added.

### A done message with an error

- One more requirement in the `local-application` spec, implemented in `manager-core`.

### A full system or a failed manager launch

- If deleting the task folder or the response queue fails, it is a failed step as usual, and the client lists what it left.

### EC2's code of a missing permission

- `AwsErrors.isPermanentAccessFailure` gets the code, with its test.
