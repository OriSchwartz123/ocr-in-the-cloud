# local-application Specification

## Purpose
Defines the behavior of the local application (the client): its command-line arguments and their validation, and, as later changes add them, how it submits a task, waits for its done message and builds the HTML output.

## Requirements

### Requirement: Argument order

The local application SHALL accept the arguments `inputFileName outputFileName manager-clients-n worker-files-n [terminate]`, in this order: four required arguments, and an optional fifth.

#### Scenario: Four arguments
- **WHEN** the local application starts with `input.txt out.html 2 5` and `input.txt` exists
- **THEN** it accepts them: input file `input.txt`, output file `out.html`, manager-clients-n 2, worker-files-n 5, and no `terminate`

#### Scenario: Five arguments with terminate
- **WHEN** the local application starts with `input.txt out.html 2 5 terminate` and `input.txt` exists
- **THEN** it accepts them, with `terminate` given

### Requirement: Wrong number of arguments

The local application SHALL reject fewer than four or more than five arguments, print a usage line that shows the argument order, and exit with a non-zero status.

#### Scenario: Three arguments
- **WHEN** the local application starts with `input.txt out.html 2`
- **THEN** it prints the usage line and exits with a non-zero status

### Requirement: The fifth argument must be terminate

When a fifth argument is given, it SHALL be exactly `terminate`; any other value SHALL be rejected with an error that names it.

#### Scenario: A typo in terminate
- **WHEN** the local application starts with `input.txt out.html 2 5 terminat`
- **THEN** it exits with a non-zero status and an error that names `terminat`

### Requirement: The two n values are positive integers

manager-clients-n and worker-files-n SHALL be positive integers. A value that is not an integer, or is 0 or negative, SHALL be rejected with an error that names the argument.

#### Scenario: worker-files-n is zero
- **WHEN** the local application starts with `input.txt out.html 2 0`
- **THEN** it exits with a non-zero status and an error that names worker-files-n

#### Scenario: manager-clients-n is not a number
- **WHEN** the local application starts with `input.txt out.html two 5`
- **THEN** it exits with a non-zero status and an error that names manager-clients-n

### Requirement: The input file must exist

The input file SHALL be an existing, readable regular file. The checks of the output file are in the requirements "The folder of the output file must exist", "The output file name must not be empty", "The output file must not be the input file" and "The output file must not be a folder".

#### Scenario: Input file does not exist
- **WHEN** the local application starts with `missing.txt out.html 2 5` and `missing.txt` does not exist
- **THEN** it exits with a non-zero status and an error that names `missing.txt`

### Requirement: Arguments are validated before settings and before AWS

The local application SHALL validate its arguments first, then load its settings (see `system-settings`), and only then do any other work. An error in either SHALL stop it before any call to AWS.

#### Scenario: Bad arguments and a missing settings file
- **WHEN** the local application starts with three arguments and `config/app.properties` does not exist
- **THEN** it reports the argument error, prints the usage line, and exits with a non-zero status, without a call to AWS

### Requirement: The HTML document

The HTML output SHALL start with `<!DOCTYPE html>`, have a head that declares `<meta charset="utf-8">` and the title `OCR`, and a body with one `<p>` per line of the summary file, each one closed. The file SHALL be written in UTF-8 (0018).

#### Scenario: The head and the body
- **WHEN** the HTML is built from a summary file of two lines
- **THEN** it starts with `<!DOCTYPE html>`, its head has `<meta charset="utf-8">` and `<title>OCR</title>`, and its body has exactly two `<p>` elements, each closed with `</p>`

#### Scenario: A character outside windows-1252
- **WHEN** an extracted text contains `שלום` or `€`
- **THEN** the output file shows those characters unchanged when opened in a browser

### Requirement: One HTML entry per summary line, in order

The HTML output SHALL contain exactly one entry per line of the summary file, in the order of the summary file, which is line-number order (0006). Two lines with the same link SHALL give two entries (0005).

#### Scenario: Three lines
- **WHEN** the HTML is built from a summary file with the line numbers 1, 2 and 3
- **THEN** it has three entries, for line 1, line 2 and line 3, in this order

#### Scenario: The same link twice
- **WHEN** the summary file has the same link on line 1 and on line 2, each with its own text
- **THEN** the HTML has two entries for that link, each with the text of its own line

### Requirement: The entry of a successful image

The entry of a successful line SHALL be `<p><img src="LINK"><br>TEXT</p>`, with the link from the summary line and the text read from the S3 location in it (0006, 0017). The line breaks at the end of the text SHALL be removed (0018), and each other line break (`\n`, `\r\n` or `\r`) SHALL become `<br>` (0018). Spaces and tabs SHALL be kept.

#### Scenario: A one-line text
- **WHEN** the HTML is built from a successful summary line with the link `http://example.com/a.png` whose text, at its location, is `3D Text`
- **THEN** its entry is `<p><img src="http://example.com/a.png"><br>3D Text</p>`

#### Scenario: A text of two lines
- **WHEN** the text at the location of a successful line is `first` and `second`, separated by `\n` or by `\r\n`
- **THEN** its entry shows `first<br>second` after the image, with one `<br>` between them

#### Scenario: Line breaks at the end of the text
- **WHEN** the text at the location of a successful line is `3D Text` followed by `\n`, or by `\r\n\r\n`
- **THEN** its entry is `<p><img src="LINK"><br>3D Text</p>`, with no `<br>` after the text

#### Scenario: Spaces at the end are kept
- **WHEN** the text is `3D Text ` with a space before a final `\n`
- **THEN** the line break is removed and the space is kept

#### Scenario: A text of line breaks only
- **WHEN** the text is `\n\n`
- **THEN** the entry is that of an empty text

#### Scenario: An empty text
- **WHEN** the text at the location of a successful line is empty
- **THEN** the entry has the image and no text, and it is not shown as an error (0013)

### Requirement: The entry of an image that failed

The entry of a failed line SHALL be `<p>LINK DESCRIPTION</p>`: the link from the summary line, one space, and its error description, with no image (0006, 0018).

#### Scenario: A link that was not found
- **WHEN** the HTML is built from a failed summary line with the link `http://example.com/missing.png` and the error description `HTTP 404`
- **THEN** its entry is `<p>http://example.com/missing.png HTTP 404</p>`, and it has no `<img>`

### Requirement: A missing text is an error entry

When there is no text at the S3 location of a successful line, that line SHALL be shown as the entry of an image that failed, with its link and the description `text missing`, and the entries of the other lines SHALL be written as usual (0018).

#### Scenario: The text of line 2 is missing
- **WHEN** the summary file has three successful lines, and there is no text at the location of line 2
- **THEN** the output has three entries: line 1 and line 3 with their texts, and line 2 as `<p>LINK text missing</p>` with the link of line 2

### Requirement: A text that cannot be read is an error entry

When a text exists at the S3 location of a successful line but cannot be read, that line SHALL be shown as the entry of an image that failed, with its link and the description `text unreadable`, and the other entries SHALL be written as usual (0018). A text SHALL be decoded as UTF-8 so that invalid bytes are reported as an error; they SHALL NOT be replaced.

#### Scenario: Invalid UTF-8
- **WHEN** the text of line 2 contains the byte `0xFF`, which is not valid UTF-8
- **THEN** line 2 is `<p>LINK text unreadable</p>`, the output contains no `�`, and lines 1 and 3 are written

#### Scenario: Missing and unreadable are told apart
- **WHEN** the text of line 1 is missing and the text of line 2 is not valid UTF-8
- **THEN** line 1 has the description `text missing` and line 2 has `text unreadable`

### Requirement: An unusable summary file stops the client

When the summary file cannot be read, the local application SHALL stop with an error that names the line of the file and the reason, and SHALL NOT write the output file (0018). This covers a line that is invalid (see `storage-layout`) and a line that is the JSON value `null`. It is found before any output is written. A summary file that does not exist is covered by the requirement "A summary file that does not exist stops the client".

#### Scenario: An invalid line
- **WHEN** line 2 of a summary file of three lines is not valid JSON
- **THEN** the error names line 2 of the summary file, and no output file and no temporary file exist afterwards

#### Scenario: A line that is the JSON value null
- **WHEN** line 2 of a summary file of three lines is `null`
- **THEN** the error names line 2 of the summary file, and no output file and no temporary file exist afterwards

#### Scenario: An empty line at the end
- **WHEN** the summary file ends with a line break after its last line
- **THEN** it is read as usual, and the empty line after the line break is not an error

### Requirement: A summary line that cannot be written as UTF-8 stops the client

When a link or an error description of the summary file cannot be written as UTF-8 (an unpaired surrogate), the local application SHALL stop with an error that names the line and says which field cannot be written, and SHALL NOT write the output file (0018). It is found before any output is written.

#### Scenario: A link that cannot be written as UTF-8
- **WHEN** the link on line 2 contains an unpaired surrogate, such as the JSON escape `\ud800`
- **THEN** the error names line 2 and says that the link cannot be written as UTF-8, and no output file and no temporary file exist afterwards

#### Scenario: An error description that cannot be written as UTF-8
- **WHEN** the error description on line 2 contains an unpaired surrogate
- **THEN** the error names line 2 and says that the error description cannot be written as UTF-8, and no output file and no temporary file exist afterwards

#### Scenario: A character outside the basic plane is not an error
- **WHEN** a link or an error description contains a character written as a valid surrogate pair, such as `😀`
- **THEN** the line is accepted

### Requirement: The line numbers of the summary file must increase

When the line numbers of the summary file repeat or decrease, the local application SHALL stop with an error that names both line numbers, and SHALL NOT write the output file (0018). It is found before any output is written.

#### Scenario: Line numbers out of order
- **WHEN** the summary file has the line numbers 1, 3 and 2, in this order
- **THEN** the error names both line numbers, and no output file is written

### Requirement: Every text in the HTML is escaped

Every text inserted into the HTML SHALL be escaped first: the extracted text, the link and the error description, both inside an element and inside an attribute value. No inserted text SHALL be able to add an element or an attribute, or end one early (0006).

#### Scenario: OCR text with HTML characters
- **WHEN** an extracted text is `<b>a & "b"</b>`
- **THEN** the browser shows exactly `<b>a & "b"</b>` as text, and the HTML contains no `<b>` element

#### Scenario: A link with a quote
- **WHEN** a link contains `"` or `>`, such as `http://example.com/a.png?x="><script>`
- **THEN** the image source is that whole link, and the HTML contains no `<script>` element

#### Scenario: An error description with HTML characters
- **WHEN** an error description contains `<` or `&`
- **THEN** the browser shows them as text

### Requirement: The HTML is written to the output file

The local application SHALL write the HTML to a temporary file in the folder of `outputFileName`, and only when the whole HTML has been written, rename it to `outputFileName`, replacing an existing file (0019). When writing fails, the error reported SHALL be the one that caused the failure, even if deleting the temporary file fails as well.

#### Scenario: Writing the output
- **WHEN** the HTML of a summary file has been built, and `outputFileName` is `out.html` in a folder that exists
- **THEN** `out.html` contains that HTML, and no temporary file is left in the folder

#### Scenario: The output file already exists
- **WHEN** `out.html` already exists with other content
- **THEN** it is replaced by the new HTML

#### Scenario: A failure in the middle
- **WHEN** building the HTML fails after some entries have been written
- **THEN** `outputFileName` is not created, an existing `outputFileName` is left unchanged, and the temporary file is deleted

#### Scenario: The temporary file cannot be deleted
- **WHEN** building the HTML fails, and deleting the temporary file fails too
- **THEN** the error reported is the one that caused the building to fail, and the failure to delete is attached to it and not lost

### Requirement: The folder of the output file must exist

The folder of `outputFileName` SHALL be an existing folder, checked at startup with the other arguments and before any call to AWS, and again when the file is written. The local application SHALL NOT create it (0019). A name with no folder refers to the working directory.

#### Scenario: The folder does not exist
- **WHEN** the local application starts with `input.txt missing-folder/out.html 2 5`, and `missing-folder` does not exist
- **THEN** it exits with a non-zero status and an error that names `missing-folder`, before the settings are loaded

#### Scenario: A name with no folder
- **WHEN** the local application starts with `input.txt out.html 2 5`
- **THEN** the folder of the output file is the working directory, and the arguments are accepted

### Requirement: The output file name must not be empty

An empty `outputFileName` SHALL be rejected at startup, with an error that names outputFileName (0019).

#### Scenario: An empty output name
- **WHEN** the local application starts with `input.txt "" 2 5`
- **THEN** it exits with a non-zero status and an error that names outputFileName

### Requirement: The output file must not be the input file

An `outputFileName` that is the same file as `inputFileName` on the file system SHALL be rejected at startup, with an error that names both (0019).

#### Scenario: The same file by another name
- **WHEN** the local application starts with `input.txt ./input.txt 2 5`
- **THEN** it exits with a non-zero status and an error that names both arguments, and `input.txt` is unchanged

### Requirement: The output file must not be a folder

An `outputFileName` that is an existing folder SHALL be rejected at startup, with an error that names it, before the settings are loaded and before any call to AWS (0019).

#### Scenario: An existing folder as the output
- **WHEN** the local application starts with `input.txt samples 2 5`, and `samples` is an existing folder
- **THEN** it exits with a non-zero status and an error that names `samples`, and the folder is unchanged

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

After it sends the new task, the local application SHALL receive from its response queue with long polling (0007), with no fixed limit on the time it waits in all (0008), until it receives a done message with its own task ID, and SHALL run the safety net of the `lifecycle-and-cleanup` spec between its receives (0008). It SHALL NOT delete the done message before the HTML is built (0007).

#### Scenario: No message yet
- **WHEN** a receive from the response queue returns no message
- **THEN** the local application receives again

#### Scenario: Its own done message
- **WHEN** the local application receives a done message with its own task ID
- **THEN** it stops waiting and builds the HTML, and the done message is still in the queue while the HTML is built

#### Scenario: The safety net runs while it waits
- **WHEN** the local application has waited for more than one minute
- **THEN** it has read the managers at least once since it sent the new task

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

When `terminate` was given, the local application SHALL send a `terminate` message, whose client ID is its task ID, to the shared input queue at the end of its run, after a success and after any failed step, except after expired credentials and when the shared input queue does not exist (0005, 0008, 0020). After it, the local application SHALL mark the managers for shutdown, by the `lifecycle-and-cleanup` spec.

#### Scenario: A successful run with terminate
- **WHEN** a run with `terminate` ends successfully
- **THEN** a `terminate` message whose client ID is the task ID of the run is in the shared input queue, after the task folder was deleted, and every manager is marked for shutdown after it

#### Scenario: A failed HTML build with terminate
- **WHEN** a run with `terminate` fails to build the HTML
- **THEN** a `terminate` message is still sent, the managers are marked, and the exit status is 1

#### Scenario: Without terminate
- **WHEN** a run without `terminate` ends, successfully or not
- **THEN** no `terminate` message is sent, and no manager is marked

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
- **WHEN** a call fails with `AccessDenied`, `AccessDeniedException`, `NotAuthorized`, `InvalidAccessKeyId`, `InvalidClientTokenId`, `SignatureDoesNotMatch` or `UnauthorizedOperation`
- **THEN** the run stops, and the message has the error code and says that `terminate` was not sent if it was given

#### Scenario: Permission denied while waiting
- **WHEN** a receive in the waiting loop fails with `AccessDeniedException`
- **THEN** the message says that AWS refused the credentials or the permissions, no pause is made and no further receive, no `terminate` is sent, and the exit status is 1

#### Scenario: Permission denied while a text is read
- **WHEN** the read of a text fails with `AccessDenied`
- **THEN** the HTML build stops, no output file is written, and the message is the one above

#### Scenario: Permission denied while launching a manager
- **WHEN** the launch request of a manager fails with `UnauthorizedOperation`
- **THEN** the run stops with the message above, and the exit status is 1

### Requirement: An input file with no links is rejected at startup

The local application SHALL reject at startup, with the checks of its arguments and before any call to AWS, an input file that has no line with a link, by the same rule as the manager (0023): a file with no bytes, or only lines that are empty or have only spaces and tabs. The error SHALL name the input file and exit with status 1.

#### Scenario: An empty input file
- **WHEN** the local application is run with an input file that has no bytes
- **THEN** it exits with status 1 and an error that names the input file and says it has no links, and makes no call to AWS

#### Scenario: Only blank lines
- **WHEN** the input file is `\r\n  \n\t\n`
- **THEN** it is rejected in the same way

#### Scenario: One link
- **WHEN** the input file has one line with a link and any number of blank lines
- **THEN** it is accepted

#### Scenario: A line that is not valid UTF-8
- **WHEN** the only line that is not blank has an invalid byte
- **THEN** it is accepted, since the manager gives it an error line

### Requirement: A done message with an error stops the client

When the client receives its done message with an error description and no summary file, it SHALL print the description, write no output file, delete the done message, its response queue and its task folder, send `terminate` if it was given (0020), and exit with status 1 (0020).

#### Scenario: The input file was not found
- **WHEN** the client receives a done message with the error `input file not found: b/tasks/x/input.txt`
- **THEN** it prints that error, writes no output file, deletes the message, its response queue and `tasks/x/`, and exits with status 1

#### Scenario: With terminate
- **WHEN** the same happens to a client run with `terminate`
- **THEN** it also sends the `terminate` message before it exits

### Requirement: The client launches a manager only when none is available

After it creates its response queue and before it sends its new task, the local application SHALL read the managers' tags, and SHALL launch a manager only when there is no available manager (0002, 0020). When there is an available manager, it SHALL NOT launch one, and SHALL only send its task to the shared input queue (0001).

#### Scenario: An available manager exists
- **WHEN** a client starts while an available manager is running
- **THEN** no instance is launched, and the new task is sent to the shared input queue

#### Scenario: No manager exists
- **WHEN** a client starts while no manager of the system is running, and the global instance cap has a free slot
- **THEN** it launches one manager, and then sends the new task to the shared input queue

### Requirement: The client uploads the JARs before it launches a manager

Before it launches a manager, the local application SHALL look for `manager.jar` and `worker.jar` in the folder of its own JAR, and upload each to `jars/` in the bucket when it is missing there or differs from the local file (0009, "Uploading the JARs"). When it launches no manager, it SHALL upload nothing.

#### Scenario: The JARs are missing in S3
- **WHEN** a client launches a manager, and `jars/` in the bucket is empty
- **THEN** `jars/manager.jar` and `jars/worker.jar` are uploaded before the manager is launched

#### Scenario: The JARs are the same
- **WHEN** a client launches a manager, and both objects in `jars/` are the same as the local files
- **THEN** nothing is uploaded

#### Scenario: An available manager
- **WHEN** a client finds an available manager
- **THEN** nothing is uploaded to `jars/`

### Requirement: A full system is reported

When there is no available manager and the global instance cap is full, the local application SHALL NOT launch an instance, SHALL delete its task folder and its response queue, print that the system is full and that the run should be tried again later, send `terminate` if it was given, and exit with status 1 (0003, 0020).

#### Scenario: The cap is full
- **WHEN** a client finds no available manager, and the system's instances already fill the global instance cap
- **THEN** no instance is launched, no new task is sent, the task folder and the response queue are deleted, the message says that the system is full and to try again later, and the exit status is 1

### Requirement: A failed manager launch is reported

When launching the manager fails, the local application SHALL delete its task folder and its response queue, print that the launch failed and that the run should be tried again later, send `terminate` if it was given, and exit with status 1 (0003, 0020).

#### Scenario: The launch call fails
- **WHEN** a client finds no available manager, has a free slot, and the launch request fails after the SDK's retries
- **THEN** no new task is sent, the task folder and the response queue are deleted, the message says that launching the manager failed and to try again later, and the exit status is 1
