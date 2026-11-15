# worker Specification

## Purpose
Defines how a worker processes one image task: downloading the image from its link, recognizing its text with OCR, and classifying every failure as a permanent error or a transient error, so that each image ends in exactly one outcome.

## Requirements

### Requirement: Processing an image ends in exactly one outcome

Processing the image at a link SHALL end in exactly one of three outcomes, and SHALL NOT throw: a success with the extracted text; a permanent error with a short error description; or a transient error. Only a permanent error carries an error description, because only a permanent error becomes an error result (0007).

#### Scenario: A readable image
- **WHEN** the link points to a PNG image that contains the text `HELLO`
- **THEN** the outcome is a success, and its text contains `HELLO`

### Requirement: Permanent errors

Each of these SHALL end in a permanent error with the given description (0013): a link that is not a valid `http` or `https` URI with a host (`invalid link`), found without any connection; a host that does not exist (`host not found`); a status other than 200 that is not a transient error (`HTTP <status>`); an image above 10 MB or 25 million pixels (`image too large`...); a body that is empty or not an image (`not an image`); no OCR result (`OCR failed`).

#### Scenario: Another scheme
- **WHEN** the link is `ftp://example.com/a.png`
- **THEN** the outcome is a permanent error with the description `invalid link`, and no connection is made

#### Scenario: Not a URI
- **WHEN** the link is `http://exa mple.com/a.png`
- **THEN** the outcome is a permanent error with the description `invalid link`

#### Scenario: Unknown host
- **WHEN** the link is `http://host-that-does-not-exist.invalid/a.png`
- **THEN** the outcome is a permanent error with the description `host not found`

#### Scenario: Not found
- **WHEN** the server answers with status 404
- **THEN** the outcome is a permanent error with the description `HTTP 404`

#### Scenario: No permission
- **WHEN** the server answers with status 403
- **THEN** the outcome is a permanent error with the description `HTTP 403`

#### Scenario: Content-Length above the limit
- **WHEN** the server answers with status 200 and `Content-Length` of 20 MB
- **THEN** the outcome is a permanent error whose description starts with `image too large`, and the body is not read

#### Scenario: No Content-Length, and a body above the limit
- **WHEN** the server answers with status 200, without `Content-Length`, and sends more than 10 MB
- **THEN** the outcome is a permanent error whose description starts with `image too large`, and no more than 10 MB of the body is read

#### Scenario: A small file with many pixels
- **WHEN** the link points to a PNG file of less than 1 MB with 6,000 × 5,000 pixels
- **THEN** the outcome is a permanent error whose description starts with `image too large`, and the image is not decoded or passed to OCR

#### Scenario: An HTML page with status 200
- **WHEN** the server answers with status 200 and an HTML page
- **THEN** the outcome is a permanent error with the description `not an image`

#### Scenario: An empty body
- **WHEN** the server answers with status 200 and an empty body
- **THEN** the outcome is a permanent error with the description `not an image`

#### Scenario: The engine returns no result
- **WHEN** the OCR engine returns no text, as opposed to an empty text, for an image that was read
- **THEN** the outcome is a permanent error with the description `OCR failed`

### Requirement: Transient errors

Each of these SHALL end in a transient error (0013): a connection that is refused or cannot be made for a reason other than an unknown host; a connection lost while the response is read; connecting for more than 15 seconds, or a whole request of more than 30 seconds; status 408, 429 or 5xx; an out-of-memory error during the download or the OCR, after which the next image SHALL be processed normally; and any exception that is on neither list (0007).

#### Scenario: Connection refused
- **WHEN** the link points to a port on the local computer where nothing listens
- **THEN** the outcome is a transient error

#### Scenario: Connection closed in the middle of the body
- **WHEN** the server sends status 200 and part of the body, then closes the connection
- **THEN** the outcome is a transient error

#### Scenario: A server that does not answer in time
- **WHEN** the server accepts the connection and sends no response for more than 30 seconds
- **THEN** the outcome is a transient error, at most a few seconds after 30 seconds from the start of the request

#### Scenario: Server error
- **WHEN** the server answers with status 503
- **THEN** the outcome is a transient error

#### Scenario: Too many requests
- **WHEN** the server answers with status 429
- **THEN** the outcome is a transient error

#### Scenario: Out of memory during OCR
- **WHEN** an out-of-memory error is thrown while an image is processed
- **THEN** the outcome is a transient error, and the next image is processed normally

#### Scenario: An exception that is on neither list
- **WHEN** processing fails with an exception that is not on the list of permanent errors or on the list of transient errors
- **THEN** the outcome is a transient error (0007)

### Requirement: Redirects are followed, except from https to http

The download SHALL follow redirects, except a redirect from `https` to `http`. The status after the redirects is the one that is classified: only status 200 SHALL continue to the size checks and the OCR, and a redirect that is not followed SHALL be classified by its own status.

#### Scenario: Redirect to the image
- **WHEN** the server answers with status 301 and a `Location` of an image on the same server
- **THEN** the image is downloaded, and the outcome is the outcome for that image

### Requirement: An image without text is a success

When OCR runs on an image and finds no text, the outcome SHALL be a success with an empty text, because the assignment says a worker identifies the text in an image "if any" (assignment p. 1; 0013).

#### Scenario: A blank image
- **WHEN** the link points to a white PNG image with no text
- **THEN** the outcome is a success, and its text is empty or contains only whitespace

### Requirement: The error description is short

The error description of a permanent error SHALL be one line of at most 200 characters, with no stack trace, because it is the "short exception description" of the output line (assignment p. 3).

#### Scenario: Description of a missing image
- **WHEN** the server answers with status 404
- **THEN** the error description is exactly `HTTP 404`

### Requirement: No downloaded file is left behind

After processing an image, whatever its outcome, the downloaded file SHALL no longer exist on the local disk.

#### Scenario: After a successful image and after a failed one
- **WHEN** one image is processed with a success, and another with the error `not an image`
- **THEN** no file that the processing created remains in the temporary folder

### Requirement: OCR engines are independent

Each OCR engine SHALL be initialized once and reused for every image it processes. Several engines SHALL be able to exist in one process at the same time, with no state shared between them, so that a later change can give each thread its own engine. One engine SHALL NOT be used by more than one thread at a time.

#### Scenario: Two images in a row
- **WHEN** one engine processes two images one after the other
- **THEN** the language data is loaded once, not once per image

#### Scenario: Two engines in one process
- **WHEN** two engines are created in the same process, each processes an image, and then the first is closed
- **THEN** both images are recognized, and the second engine still recognizes an image after the first was closed

### Requirement: The worker requires the folder of the language data

The worker SHALL require the argument `ocr.tessdata=<folder>` (0014). At startup, before any other work, it SHALL check that the folder contains `eng.traineddata` and initialize the OCR engine. If the argument is missing, the file is not there, or the initialization fails, the worker SHALL print an error and exit with a non-zero status.

#### Scenario: The argument is missing
- **WHEN** the worker starts with the six settings arguments and without `ocr.tessdata`
- **THEN** it exits with a non-zero status and an error that names `ocr.tessdata`

#### Scenario: The folder has no language data
- **WHEN** the worker starts with `ocr.tessdata` pointing to an empty folder
- **THEN** it exits with a non-zero status and an error that names `eng.traineddata` and the folder

#### Scenario: A valid folder
- **WHEN** the worker starts with valid arguments and `ocr.tessdata` pointing to a folder that contains `eng.traineddata`
- **THEN** it initializes its OCR engines and starts receiving from its worker queue

### Requirement: The worker receives image tasks from its worker queue

The worker SHALL receive from the worker queue whose URL it was given at startup (0001), through the shared receive method, with the image task as the only type that the queue carries (0012). Any other message SHALL be logged and deleted, and nothing SHALL be sent for it.

#### Scenario: An image task
- **WHEN** an image task with task ID `T`, line 7 and a link is in the worker queue
- **THEN** the worker receives it and processes the image at that link

#### Scenario: A message of another type
- **WHEN** a done message is in the worker queue
- **THEN** the worker logs it with the queue and the SQS message ID, deletes it, sends nothing, and goes on receiving

### Requirement: An image task received more than 3 times ends with an error result

When the receive count of an image task is greater than 3, the worker SHALL NOT process the image. It SHALL send an error result with the description `failed after 3 attempts` to its results queue, and only then delete the message (0007).

#### Scenario: A fourth receive
- **WHEN** the worker receives an image task with a receive count of 4
- **THEN** no download is made, an OCR result with success false and the description `failed after 3 attempts` is in the results queue, and the image task is deleted after it was sent

#### Scenario: A third receive
- **WHEN** the worker receives an image task with a receive count of 3
- **THEN** it processes the image

### Requirement: A success is uploaded, sent and only then deleted

When the image is processed with a success, the worker SHALL upload the text to S3, then send an OCR result with success true and the text's S3 location to its results queue, and only then delete the image task (0006, 0007). The result SHALL hold the task ID, line number and link of the image task (0005).

#### Scenario: A readable image
- **WHEN** the worker processes an image task with task ID `T` and line 7, and the outcome is a success with the text `HELLO`
- **THEN** the text `HELLO` is in S3 at the location in the result, the result has task ID `T`, line 7 and the link, and the calls come in the order: upload, send, delete

#### Scenario: An empty text
- **WHEN** the outcome is a success with an empty text
- **THEN** an empty text object is uploaded, and a successful result is sent with its location

### Requirement: A permanent error is sent and only then deleted

When the image is processed with a permanent error, the worker SHALL send an OCR result with success false and the error description, and only then delete the image task (0007, 0013). It SHALL NOT upload anything.

#### Scenario: A missing image
- **WHEN** the link of an image task answers with status 404
- **THEN** a result with success false and the description `HTTP 404` is in the results queue, the image task is deleted after it, and nothing is uploaded to S3

### Requirement: A transient error releases the message and sends nothing

When the image is processed with a transient error, the worker SHALL NOT send a result and SHALL NOT delete the image task. It SHALL release the message by setting its visibility timeout to 0, and log the reason (0007, 0013).

#### Scenario: A server error
- **WHEN** the link of an image task answers with status 503
- **THEN** no result is sent, the image task can be received again at once with a receive count one higher, and the log names the link and `HTTP 503`

#### Scenario: Three transient errors in a row
- **WHEN** the link of an image task answers with status 503 on every attempt
- **THEN** after the third release, the fourth receive sends the result `failed after 3 attempts` and deletes the message

### Requirement: The visibility timeout is extended while an image is processed

While the worker processes an image task, it SHALL set the message's visibility timeout to 60 seconds every 20 seconds (0007). It SHALL stop extending a message before it deletes or releases it, so that no extension follows a release.

#### Scenario: A slow image
- **WHEN** processing an image task takes 70 seconds, in a worker queue with a visibility timeout of 60 seconds
- **THEN** no other consumer receives the message during the processing, and the message is deleted afterwards

#### Scenario: No extension after a release
- **WHEN** an image task ends with a transient error and is released
- **THEN** no extension of that message is made after the release

### Requirement: The extension survives its own failures

Every round of extensions SHALL catch every exception and error, and log it, so that a failure in one round never stops later rounds (0021). A failed extension of one message SHALL NOT keep the other registered messages from being extended in the same round.

#### Scenario: A round that throws
- **WHEN** a round of extensions fails with an unexpected exception
- **THEN** the exception is logged, and the next round extends every registered message again

#### Scenario: One extension fails
- **WHEN** two messages are registered, and the extension of the first fails with a network error
- **THEN** the second is extended in the same round, and the first is extended again in the next round

### Requirement: An extension that fails on a receipt handle is a harmless race

An extension that fails because the message was already deleted or released, or because its receipt handle is not valid, SHALL be logged as an expected race between the scheduler and the processing thread, and SHALL NOT stop the worker (0021). This SHALL hold for the codes `MessageNotInflight` and `ReceiptHandleIsInvalid`.

#### Scenario: The message was already deleted
- **WHEN** an extension fails with `ReceiptHandleIsInvalid`
- **THEN** a log line names the race and the line of the message, and the worker goes on receiving and processing

#### Scenario: The message is not in flight
- **WHEN** an extension fails with `MessageNotInflight`
- **THEN** the worker does not stop, and its exit status is not set

### Requirement: InvalidParameterValue is a receipt handle error in the calls that take a handle

The code `InvalidParameterValue`, which the real SQS gives for an extension with the handle of a deleted message, SHALL be handled as an error of a receipt handle in an extension, a release and a delete, and nowhere else (0021). An extension or a delete with the handle of an earlier receive may succeed, and the worker SHALL NOT try to detect it.

#### Scenario: The handle is invalid on the real SQS
- **WHEN** an extension, a release or a delete fails with `InvalidParameterValue`
- **THEN** it is logged as a race, and the worker does not stop

### Requirement: The processing time of one message is limited

The worker SHALL stop extending a message once it has been processed for 5 minutes, and log an error that names the link, the task ID and the line number (0021). The message SHALL then return to the queue by its visibility timeout.

#### Scenario: A hung OCR
- **WHEN** the OCR of an image does not return
- **THEN** the message is extended for 5 minutes, then no more; an error is logged, and the message can be received again about 60 seconds later

### Requirement: Several images are processed in parallel

The worker SHALL run 2 processing threads, each with its own receive, its own OCR engine and its own message, and SHALL NOT share an OCR engine between threads (0021). Each engine SHALL be initialized once at startup.

#### Scenario: A slow download does not stop another image
- **WHEN** one image task has a link whose server waits 25 seconds before it answers, and a second image task has a readable image
- **THEN** the result of the second image is sent before the first download ends

#### Scenario: Engines at startup
- **WHEN** the worker starts with a valid `ocr.tessdata`
- **THEN** it initializes 2 OCR engines before its first receive

### Requirement: A failed AWS call that may succeed later does not stop the worker

When a call to SQS or S3 fails after the SDK's retries with an error that is not one of those that stop the worker, the worker SHALL log it with the exception's class and go on (0021): after a failed receive it SHALL wait 20 seconds before the next receive; after a failed upload or send it SHALL release the message; after a failed delete, extension or release it SHALL go on.

#### Scenario: The upload fails
- **WHEN** uploading the text of a successful image fails with a network error
- **THEN** no result is sent, the message is released, and the worker receives its next message

#### Scenario: A receive fails
- **WHEN** a receive fails with a network error
- **THEN** the error is logged, and the next receive of that thread comes 20 seconds later

#### Scenario: The delete fails
- **WHEN** the result was sent and deleting the image task fails with a network error
- **THEN** the error is logged, and the worker goes on to the next message

### Requirement: A failure that will not change stops the worker

When a call to SQS, S3 or EC2 fails because the worker queue or the results queue does not exist, because the credentials have expired, or because of a permanent access failure (0020), the worker SHALL log one message that names the reason, stop every thread without finishing its message, and exit with status 1 (0021). An error of a receipt handle SHALL NOT stop the worker. The EC2 call is the read of its manager's heartbeat (`lifecycle-and-cleanup`, 0008).

#### Scenario: The worker queue was deleted
- **WHEN** a receive fails because the worker queue does not exist
- **THEN** the worker logs that its manager's queues are gone, makes no further call, and exits with status 1

#### Scenario: Expired credentials
- **WHEN** sending a result fails with the code `ExpiredToken`
- **THEN** the worker logs that the credentials have expired, makes no further call, and exits with status 1

#### Scenario: EC2 refuses the read of the heartbeat
- **WHEN** the read of the manager's instance fails with `UnauthorizedOperation`
- **THEN** the worker logs that AWS refused its access, makes no further call, and exits with status 1

### Requirement: Conditions of the worker's own environment are transient errors

Each of these SHALL end in a transient error (0007), by the rule for an exception on neither list: a temporary file that cannot be created; a download whose thread is interrupted; an OCR engine that is already closed; and a downloaded file whose size cannot be read (P2).

#### Scenario: No temporary folder
- **WHEN** the folder for downloaded files does not exist
- **THEN** the outcome is a transient error

#### Scenario: An interrupted download
- **WHEN** the thread of a download is interrupted while it waits for the server
- **THEN** the outcome is a transient error, and the thread is still marked as interrupted

#### Scenario: A closed engine
- **WHEN** an image is recognized by an engine that was closed
- **THEN** the outcome is a transient error

#### Scenario: A file that is gone
- **WHEN** the downloaded file is deleted before the engine reads its size
- **THEN** the outcome is a transient error

### Requirement: One log line per image

The worker SHALL log one info line for every image it processes, whatever the outcome, with the task ID, the line number, the outcome (success, permanent error or transient error), and the time in milliseconds of the download and of the OCR (0024).

#### Scenario: A successful image
- **WHEN** a worker processes the image task of line 3 of a task, and its OCR succeeds
- **THEN** its log has one info line with the task ID, line 3, the outcome success, and the two times

#### Scenario: A permanent error
- **WHEN** a worker processes an image task whose link gives `HTTP 404`
- **THEN** its log has one info line for that image, with the outcome permanent error and the time of the download

### Requirement: A rejected response keeps its own error on an HTTP/2 stream

When the worker's downloader rejects a response (a status other than 200, a `Content-Length` above the limit, or a body that passes the limit), it SHALL report its own rejection (`HTTP <status>`, `image too large: more than 10 MB`), and not an error of the connection that its cancel of the body causes, whether the response came over HTTP/1.1 or over HTTP/2 (0013).

#### Scenario: A 404 over HTTP/2
- **WHEN** a link redirects to a server that speaks HTTP/2 and answers `404`
- **THEN** the image ends with the permanent error `HTTP 404`, and not with a transient `Stream N cancelled`

#### Scenario: A content length above the limit over HTTP/2
- **WHEN** a server that speaks HTTP/2 answers `200` with a `Content-Length` of 11 MB
- **THEN** the image ends with the permanent error `image too large: more than 10 MB`
