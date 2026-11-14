# Spec Delta

## ADDED Requirements

### Requirement: A new task ID for every run

Each run of the local application SHALL generate a new random UUID as its task ID (0005). The task ID SHALL name its response queue and its task folder in S3.

#### Scenario: Two runs
- **WHEN** the local application is run twice with the same arguments
- **THEN** the two runs have different task IDs, different response queues and different task folders

### Requirement: The bucket and the shared input queue are created if they do not exist

Before it uploads anything, the local application SHALL create the bucket of `s3.bucket` and the shared input queue if they do not exist, and use them as they are if they do (0001, 0006).

#### Scenario: Nothing exists yet
- **WHEN** the local application starts, and neither the bucket nor the shared input queue exists
- **THEN** both exist afterwards, and the shared input queue has a visibility timeout of 60 seconds

#### Scenario: Both exist
- **WHEN** the local application starts, and the bucket and the shared input queue already exist
- **THEN** it uses them, with no error, and the objects and messages already in them are unchanged

### Requirement: The input file and the response queue exist before the new task is sent

The local application SHALL upload its input file and create its response queue `dsp-ocr-response-<task ID>` before it sends the new task message (0001, 0006).

#### Scenario: The order of startup
- **WHEN** the local application sends its new task message
- **THEN** the input file is already at its location in S3, and the response queue already exists

### Requirement: The new task message

The local application SHALL send one new task message to the shared input queue, with its task ID, the S3 location of its input file, the queue URL of its response queue, and its worker-files-n and manager-clients-n (0005).

#### Scenario: The fields of the message
- **WHEN** the local application is run with `input.txt out.html 2 5`
- **THEN** the shared input queue receives one new task message with its task ID, the location `tasks/<task ID>/input.txt` in the bucket of `s3.bucket`, the URL of `dsp-ocr-response-<task ID>`, worker-files-n 5 and manager-clients-n 2

### Requirement: Waiting for the done message

After it sends the new task, the local application SHALL receive from its response queue with long polling (0007), with no fixed limit on the time it waits in all (0008), until it receives a done message with its own task ID. It SHALL NOT delete the done message before the HTML is built (0007).

#### Scenario: No message yet
- **WHEN** a receive from the response queue returns no message
- **THEN** the local application receives again

#### Scenario: Its own done message
- **WHEN** the local application receives a done message with its own task ID
- **THEN** it stops waiting and builds the HTML, and the done message is still in the queue while the HTML is built

### Requirement: A done message of another task is logged and deleted

A valid done message whose task ID is not the local application's own SHALL be logged as an error, with the queue, the SQS message ID, both task IDs and the first 500 characters of the body, and deleted; the local application SHALL keep waiting for its own done message (0012).

#### Scenario: Another task's done message first
- **WHEN** the response queue holds a done message of another task, and then the done message of this task
- **THEN** the first is logged with both task IDs and deleted, and the HTML is built from the second

### Requirement: A failed round of the waiting loop

When a receive from the response queue fails after the SDK's retries, for a reason other than expired credentials or a response queue that no longer exists, the local application SHALL log the failure, wait 20 seconds, and start the next round (0020).

#### Scenario: The network is down for one round
- **WHEN** one receive fails with a network error, and the next one returns the done message
- **THEN** the failure is logged, the next receive starts 20 seconds after the failure, and the HTML is built

### Requirement: A response queue that no longer exists stops the waiting

When a receive fails because the response queue no longer exists, the local application SHALL stop waiting, print that its response queue was deleted while it waited, and exit with status 1, with no retry (0020).

#### Scenario: The response queue was deleted
- **WHEN** the response queue is deleted while the local application waits
- **THEN** it prints that the response queue was deleted while it waited, makes no further receive, and exits with status 1

### Requirement: The summary file is read from the location in the done message

The local application SHALL read the summary file from the S3 location given in its done message, and the texts from the S3 locations given in the summary file (0006, 0017).

#### Scenario: A location in the done message
- **WHEN** the done message gives the summary file at the key `tasks/<task ID>/any-name` in the bucket of `s3.bucket`
- **THEN** the HTML is built from the object at that key

### Requirement: A summary file that does not exist stops the client

When there is no object at the location of the summary file given in the done message, the local application SHALL stop with the message of a broken summary file, which names the bucket and the key and says that the file does not exist, with no line of the file (0018, 0020). It SHALL NOT write the output file.

#### Scenario: No object at the location
- **WHEN** there is no object at the location of the summary file given in the done message
- **THEN** the message says that the summary file is broken, names the bucket and the key, and says that the file does not exist; no output file is written, and the exit status is 1

### Requirement: A summary file that is not valid UTF-8 stops the client

The summary file SHALL be decoded as UTF-8 so that invalid bytes are reported, and never replaced. A summary file with invalid bytes SHALL stop the local application with the message of a broken summary file, which names the bucket and the key and says that the file is not valid UTF-8, with no line of the file (0020). It SHALL NOT write the output file.

#### Scenario: The byte 0xFF in the summary file
- **WHEN** the second line of the summary file contains the byte `0xFF`
- **THEN** the message says that the summary file is broken, names the bucket and the key, and says that the file is not valid UTF-8; no output file is written, and the exit status is 1

### Requirement: A text that S3 fails to return is an error entry

When reading a text from S3 fails after the SDK's retries, for a reason other than expired credentials, that line SHALL be shown with its link and the description `text unreadable`, and the other entries SHALL be written as usual (0018, 0020).

#### Scenario: A failed read of one text
- **WHEN** the read of the text of line 2 fails with an error of the AWS SDK, and the texts of lines 1 and 3 are read
- **THEN** line 2 is `<p>LINK text unreadable</p>`, and lines 1 and 3 are written with their texts

### Requirement: Expired credentials while the texts are read stop the HTML build

When reading a text fails because the credentials have expired, the HTML build SHALL stop, no output file SHALL be written, an existing output file SHALL be unchanged, and no temporary file SHALL be left (0020).

#### Scenario: Credentials expire in the middle of the texts
- **WHEN** the text of line 2 cannot be read because the credentials have expired
- **THEN** no output file is written, no temporary file is left, and the local application ends as for expired credentials

### Requirement: Cleanup after a successful build

After the output file is written, the local application SHALL delete the done message, then its response queue, then every object of its task folder `tasks/<task ID>/`, in this order, and exit with status 0 if every step succeeded (0001, 0006, 0007).

#### Scenario: A successful run
- **WHEN** the output file has been written
- **THEN** the done message, the response queue and the task folder no longer exist, and the exit status is 0

### Requirement: A failed HTML build leaves everything for debugging

When building the HTML fails, the local application SHALL NOT delete the done message, the response queue or the task folder. It SHALL print what failed and what it left, and exit with status 1. No output file SHALL be written (0020).

#### Scenario: A broken summary file
- **WHEN** line 2 of the summary file is not valid JSON
- **THEN** the message says that the summary file is broken and names line 2, lists the response queue, the task folder `tasks/<task ID>/` and the done message as left in AWS, and the exit status is 1

#### Scenario: The output cannot be written
- **WHEN** the HTML cannot be written, because the folder of the output file has disappeared
- **THEN** the message says that the HTML could not be written and gives the reason, lists what was left in AWS, and the exit status is 1

#### Scenario: Two messages, one status
- **WHEN** one run fails with a broken summary file and another with an output that cannot be written
- **THEN** the two messages are different, and both exit statuses are 1

### Requirement: A failed step stops the client

When any other step fails after the SDK's retries, the local application SHALL NOT do the steps after it, except sending `terminate`. It SHALL print which step failed and what it left in AWS, and exit with status 1 (0020).

#### Scenario: The upload fails
- **WHEN** uploading the input file fails
- **THEN** the response queue is not created and no new task is sent, the message names the upload, and the exit status is 1

#### Scenario: Deleting the response queue fails
- **WHEN** the output file was written and the done message deleted, and deleting the response queue fails
- **THEN** the task folder is not deleted, the message names the response queue and the task folder as left, the output file stays, and the exit status is 1

### Requirement: terminate is sent at the end whatever failed

When `terminate` was given, the local application SHALL send a `terminate` message, whose client ID is its task ID, to the shared input queue at the end of its run, after a success and after any failed step, except after expired credentials and when the shared input queue does not exist (0005, 0008, 0020). This is only the message; tagging the managers is not part of it.

#### Scenario: A successful run with terminate
- **WHEN** a run with `terminate` ends successfully
- **THEN** a `terminate` message whose client ID is the task ID of the run is in the shared input queue, after the task folder was deleted

#### Scenario: A failed HTML build with terminate
- **WHEN** a run with `terminate` fails to build the HTML
- **THEN** a `terminate` message is still sent, and the exit status is 1

#### Scenario: Without terminate
- **WHEN** a run without `terminate` ends, successfully or not
- **THEN** no `terminate` message is sent

### Requirement: A failure to send terminate is reported

When sending `terminate` fails, the local application SHALL print that `terminate` was not sent, in addition to any earlier failure, and exit with status 1 (0020).

#### Scenario: Sending terminate fails after a success
- **WHEN** a run with `terminate` writes its output and cleans up, and sending `terminate` fails
- **THEN** the output file stays, the message says that `terminate` was not sent, and the exit status is 1

### Requirement: terminate never creates the shared input queue

When `terminate` was given and the run failed before it had the URL of the shared input queue, the local application SHALL look the URL up by the queue's name and SHALL NOT create the queue. If the queue does not exist, it SHALL NOT send `terminate`, SHALL log that `terminate` was not sent because the shared input queue does not exist, and exit with status 1 (0020).

#### Scenario: The bucket fails, and the queue exists
- **WHEN** a run with `terminate` fails to create the bucket, and the shared input queue already exists
- **THEN** a `terminate` message is sent to it, and the exit status is 1

#### Scenario: The bucket fails, and the queue does not exist
- **WHEN** a run with `terminate` fails to create the bucket, and there is no shared input queue
- **THEN** no queue is created, no `terminate` message is sent, the log says that `terminate` was not sent because the shared input queue does not exist, and the exit status is 1

### Requirement: No credentials stop the client before any call

After its arguments and settings were checked, and before any call to AWS, the local application SHALL check that the credentials file has credentials for its profile. If it has none, it SHALL print that no credentials were found, name the profile and say that they are copied from AWS Details, make no call to AWS, not try to send `terminate`, and exit with status 1 (0009).

#### Scenario: No credentials file
- **WHEN** the local application starts with valid arguments and settings, `terminate` given, and there is no credentials file
- **THEN** the message says that no credentials were found and names the profile `default`, no call to AWS is made, nothing is created, no `terminate` is sent, and the exit status is 1

#### Scenario: No such profile
- **WHEN** `AWS_PROFILE` names a profile that the credentials file does not have
- **THEN** the message names that profile, and no call to AWS is made

#### Scenario: Expired credentials pass the check
- **WHEN** the credentials file has credentials for the profile that have expired
- **THEN** the check passes, and the expiry is found at the first call, as in "Expired credentials stop the client"

### Requirement: Expired credentials stop the client

When any call fails because the credentials have expired, the local application SHALL print that the credentials have expired, that a new session has to be started and the client run again, and that `terminate` was not sent if it was given. It SHALL make no further call, and exit with status 1 (0020).

#### Scenario: Expired while waiting
- **WHEN** a receive in the waiting loop fails because the credentials have expired
- **THEN** the message says so and tells the user to start a new session and run the client again, no further receive is made, no `terminate` is sent, and the exit status is 1

#### Scenario: Expired at startup
- **WHEN** creating the bucket fails because the credentials have expired
- **THEN** the message of expired credentials is printed, nothing else is created or sent, and the exit status is 1

### Requirement: A permanent access failure stops the client

When any call fails with an error code of a permanent access failure, the local application SHALL stop as for expired credentials: print that AWS refused the credentials or the permissions, make no further call and no pause, send no `terminate`, and exit with status 1 (0020).

#### Scenario: The codes
- **WHEN** a call fails with `AccessDenied`, `AccessDeniedException`, `NotAuthorized`, `InvalidAccessKeyId`, `InvalidClientTokenId` or `SignatureDoesNotMatch`
- **THEN** the run stops, and the message has the error code and says that `terminate` was not sent if it was given

#### Scenario: Permission denied while waiting
- **WHEN** a receive in the waiting loop fails with `AccessDeniedException`
- **THEN** the message says that AWS refused the credentials or the permissions, no pause is made and no further receive, no `terminate` is sent, and the exit status is 1

#### Scenario: Permission denied while a text is read
- **WHEN** the read of a text fails with `AccessDenied`
- **THEN** the HTML build stops, no output file is written, and the message is the one above

## MODIFIED Requirements

### Requirement: An unusable summary file stops the client

When the summary file cannot be read, the local application SHALL stop with an error that names the line of the file and the reason, and SHALL NOT write the output file (0018). This covers a line that is invalid (see `storage-layout`), a line that is the JSON value `null`, a link or an error description that cannot be written as UTF-8 (an unpaired surrogate), and line numbers that repeat or decrease. It is found before any output is written. A summary file that does not exist is covered by the requirement "A summary file that does not exist stops the client".

#### Scenario: An invalid line
- **WHEN** line 2 of a summary file of three lines is not valid JSON
- **THEN** the error names line 2 of the summary file, and no output file and no temporary file exist afterwards

#### Scenario: A line that is the JSON value null
- **WHEN** line 2 of a summary file of three lines is `null`
- **THEN** the error names line 2 of the summary file, and no output file and no temporary file exist afterwards

#### Scenario: A link that cannot be written as UTF-8
- **WHEN** the link on line 2 contains an unpaired surrogate, such as the JSON escape `\ud800`
- **THEN** the error names line 2 and says that the link cannot be written as UTF-8, and no output file and no temporary file exist afterwards

#### Scenario: An error description that cannot be written as UTF-8
- **WHEN** the error description on line 2 contains an unpaired surrogate
- **THEN** the error names line 2 and says that the error description cannot be written as UTF-8, and no output file and no temporary file exist afterwards

#### Scenario: A character outside the basic plane is not an error
- **WHEN** a link or an error description contains a character written as a valid surrogate pair, such as `😀`
- **THEN** the line is accepted

#### Scenario: Line numbers out of order
- **WHEN** the summary file has the line numbers 1, 3 and 2, in this order
- **THEN** the error names both line numbers, and no output file is written

#### Scenario: An empty line at the end
- **WHEN** the summary file ends with a line break after its last line
- **THEN** it is read as usual, and the empty line after the line break is not an error
