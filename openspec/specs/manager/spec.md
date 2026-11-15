# manager Specification

## Purpose
Defines what the manager does with the tasks it receives: receiving them only when it has free capacity, splitting each into image tasks, collecting the OCR results by line number, writing the summary file and sending the done message, and how it handles a `terminate` message and its own failures.

## Requirements

### Requirement: The manager creates its queues at startup

At startup the manager SHALL create its worker queue, with a visibility timeout of 60 seconds, and its results queue, with the default of 30 seconds, named by its manager ID (0001). If the shared input queue does not exist, the manager SHALL create it with a visibility timeout of 60 seconds (0022).

#### Scenario: A manager starts
- **WHEN** a manager starts with the manager ID `m`
- **THEN** the queues `dsp-ocr-worker-m` (visibility timeout 60 seconds) and `dsp-ocr-results-m` (30 seconds) exist before it receives its first task

#### Scenario: Before any client
- **WHEN** a manager starts and there is no shared input queue
- **THEN** the manager creates `dsp-ocr-input` with a visibility timeout of 60 seconds, and goes on to receive from it

### Requirement: The shared input queue carries new tasks and terminate

The manager SHALL receive from the shared input queue with the new task and the `terminate` message as the two types that the queue carries (0012). A valid `terminate` message SHALL never be handled as a message that fails to decode.

#### Scenario: A terminate message
- **WHEN** the manager receives a valid `terminate` message from the shared input queue
- **THEN** it is not logged as a message that fails to decode, and it is handled by the rule of its send time

#### Scenario: A type the queue does not carry
- **WHEN** the manager receives a valid OCR result from the shared input queue
- **THEN** it is logged and deleted as a message that fails to decode (0012)

### Requirement: A task is received only when there is free capacity

The manager SHALL have at most manager-clients-n active tasks (0001, 0004). While it has that many, it SHALL NOT receive from the shared input queue; it SHALL receive again only after a task has ended. manager-clients-n is the manager's own argument, not the value in a new task (0004).

#### Scenario: A full manager
- **WHEN** a manager with manager-clients-n 1 has one active task, and a second new task is in the shared input queue
- **THEN** the manager makes no receive from the shared input queue, and the second task stays in the queue for another manager

#### Scenario: Capacity is freed
- **WHEN** that manager deletes the message of its active task after sending its done message
- **THEN** it receives from the shared input queue again, and gets the second task

#### Scenario: The n of a new task
- **WHEN** a manager started with `manager.clients.n=2` receives a new task whose `managerClientsN` is 1
- **THEN** it can still have two active tasks

### Requirement: Receiving never waits for the work of a task

The threads that receive from the shared input queue and from the results queue SHALL only receive and hand the message over; the work of a task SHALL run elsewhere (0022). Different tasks SHALL be worked on in parallel.

#### Scenario: A large file
- **WHEN** the image tasks of a task with 1,000 links are being sent
- **THEN** the manager still receives the results of its other tasks, and, with free capacity, new tasks

#### Scenario: Two tasks
- **WHEN** two tasks are active
- **THEN** the work of one does not wait for the work of the other to end

### Requirement: The work of one task runs in sequence

The work of one task (its split, the recording of each of its results, and its summary file and done message) SHALL run one piece at a time, in the order the pieces were handed over (0022). A task SHALL get exactly one summary file and one done message.

#### Scenario: The last two results together
- **WHEN** the last two results of a task are received at the same moment, by one receive after the other
- **THEN** the summary file of the task is written once, and one done message is sent

#### Scenario: A result during the split
- **WHEN** the result of line 1 arrives while the image tasks of the same task are still being sent
- **THEN** it is recorded after the piece of the split in progress, and before the next one

### Requirement: The task message is extended while the task is active

The manager SHALL set the visibility timeout of the message of every active task to 60 seconds every 20 seconds, from its receive until the message is deleted or the task is given up (0007). There SHALL be no limit on how long a task message is extended (0022).

#### Scenario: A long task
- **WHEN** a task stays active for 5 minutes
- **THEN** its message is extended about every 20 seconds for the whole time, and no other consumer receives it

#### Scenario: A task that ended
- **WHEN** the message of a task has been deleted
- **THEN** no extension of that message is made after the delete

### Requirement: The extension survives its own failures

A failed extension of a task message SHALL NOT stop the extensions of the other task messages, nor the next round. An extension that fails on a receipt handle SHALL be logged as a harmless race and SHALL NOT stop the manager (0021, 0022).

#### Scenario: One extension throws
- **WHEN** the extension of one task message throws an exception that is not a failure that will not change
- **THEN** it is logged, the other task messages are extended in the same round, and the next round extends all of them again

#### Scenario: A receipt handle error
- **WHEN** an extension fails with `ReceiptHandleIsInvalid`, `MessageNotInflight` or `InvalidParameterValue`
- **THEN** it is logged, that message is not extended again, and the manager does not stop

### Requirement: The input file is split into lines

The manager SHALL read the input file from the S3 location in the new task, as bytes, and split it at each line break into lines numbered from 1 (0023). A `\r` before a line break SHALL be removed, and the empty text after the last line break SHALL NOT be a line. The rule SHALL be the same one the client uses (0023).

#### Scenario: Unix and Windows line breaks
- **WHEN** one input file has the links `a` and `b` separated by `\n`, and another by `\r\n`
- **THEN** both give line 1 with the link `a` and line 2 with the link `b`

#### Scenario: A final line break
- **WHEN** the input file is `a\nb\n`
- **THEN** it has two lines, and no third, empty line

#### Scenario: No final line break
- **WHEN** the input file is `a\nb`
- **THEN** it has the same two lines as `a\nb\n`

### Requirement: A blank line gets no image task

A line that is empty or has only spaces and tabs SHALL be blank: it SHALL get no image task and no summary line, and the following lines SHALL keep their line numbers in the file (0023). Spaces and tabs at both ends of a link SHALL be removed; nothing inside a link SHALL be changed.

#### Scenario: A blank line in the middle
- **WHEN** the input file is `a\n\n  \nb\n`
- **THEN** there are image tasks only for line 1 (link `a`) and line 4 (link `b`)

#### Scenario: The sample input file
- **WHEN** the input file is `samples/input-example.txt`, which has 24 links, an empty 25th line and a final line break
- **THEN** there are 24 image tasks, for the line numbers 1 to 24

#### Scenario: Spaces around a link
- **WHEN** a line is ` \thttp://example.com/a.png  `
- **THEN** its image task has the link `http://example.com/a.png`

### Requirement: The input file is decoded as strict UTF-8

Each line SHALL be decoded as UTF-8 with invalid bytes reported, never replaced (0023). A line with invalid bytes SHALL get no image task; its summary line SHALL be an error with the description `the line is not valid UTF-8`, and a link with each invalid byte written as `\xNN`. A byte order mark at the start of the file SHALL be removed.

#### Scenario: An invalid byte
- **WHEN** line 2 of the input file is the bytes of `http://example.com/a` followed by the byte `0xFF`
- **THEN** no image task is sent for line 2, and its summary line is an error with the link `http://example.com/a\xFF` and the description `the line is not valid UTF-8`

#### Scenario: The other lines
- **WHEN** line 2 has an invalid byte and lines 1 and 3 are valid links
- **THEN** lines 1 and 3 get image tasks as usual

#### Scenario: A byte order mark
- **WHEN** the input file starts with the bytes `EF BB BF` followed by `http://example.com/a.png`
- **THEN** the link of line 1 is `http://example.com/a.png`

#### Scenario: Hebrew in a link
- **WHEN** a line is the UTF-8 bytes of `http://example.com/תמונה.png`
- **THEN** its image task has that link unchanged

### Requirement: One image task per link

For every line with a link, the manager SHALL send to its worker queue one image task with the task ID, the line number and the link (0005), one message per line (0022). The manager SHALL record which line numbers the task expects before it sends the first image task.

#### Scenario: A task of three links
- **WHEN** a task's input file has three links
- **THEN** the worker queue receives three image tasks, with the line numbers 1, 2 and 3 and the task's ID

#### Scenario: A link that appears twice
- **WHEN** the same link is on lines 1 and 2
- **THEN** two image tasks are sent, one for line 1 and one for line 2

### Requirement: Results are recorded by task ID and line number

The manager SHALL receive OCR results from its results queue, with the OCR result as the only type that the queue carries (0012). It SHALL record each result for its task ID and line number, and only then delete the message (0007). A second result for a line SHALL replace the first (0005).

#### Scenario: A result
- **WHEN** the manager receives a successful OCR result for line 2 of an active task
- **THEN** it records the result for line 2, and then deletes the message

#### Scenario: A duplicate result
- **WHEN** two results arrive for line 2 of the same task
- **THEN** the task still has one result for line 2, and the second result is the one in the summary file

#### Scenario: A crash before the delete
- **WHEN** recording a result throws before the message is deleted
- **THEN** the message is not deleted, and returns to the results queue

### Requirement: A result that matches no image task is logged and deleted

A result whose task ID is not active in the manager SHALL be logged as a warning and deleted. A result whose line number has no image task in its active task SHALL be logged as an error and deleted. Neither SHALL change any task (0022).

#### Scenario: A late result
- **WHEN** a result arrives for a task whose done message was already sent
- **THEN** it is logged as a warning, deleted, and no summary file is written again

#### Scenario: A line the task does not have
- **WHEN** a result for line 9 arrives for an active task with the lines 1 to 3
- **THEN** it is logged as an error and deleted, and the task still waits for its own lines

### Requirement: The summary file is written when every line has a result

When every line of a task has a result, the manager SHALL write the summary file to `tasks/<task ID>/summary.jsonl` (0006): one summary line per line of the input file that is not blank, sorted by line number, each with the fields of 0017 copied from its result, or from the manager's own error of a line that is not valid UTF-8.

#### Scenario: Three results in another order
- **WHEN** the results of lines 3, 1 and 2 arrive in this order
- **THEN** the summary file has the lines of 1, 2 and 3 in this order

#### Scenario: A failed image
- **WHEN** the result of line 2 is an error with the description `HTTP 404`
- **THEN** the summary line of line 2 is that error, with the link of the result

#### Scenario: Not before the last result
- **WHEN** a task with three lines has two results
- **THEN** no summary file of that task exists

### Requirement: The done message is sent before the task message is deleted

After the summary file is written, the manager SHALL send a done message with the task ID and the S3 location of the summary file to the response queue of the new task, and only then delete the task message and free its place (0001, 0007).

#### Scenario: A finished task
- **WHEN** the summary file of a task has been written
- **THEN** the done message is in the task's response queue before the task message is deleted from the shared input queue

#### Scenario: A crash before the done message
- **WHEN** the manager stops after writing the summary file and before sending the done message
- **THEN** the task message was not deleted, and returns to the shared input queue

### Requirement: A response queue that no longer exists does not stop the manager

If sending the done message fails because the response queue does not exist, the manager SHALL NOT stop: it SHALL delete the task folder `tasks/<task ID>/` in S3, delete the task message, free its place, and go on (0001, 0006, 0022).

#### Scenario: The client was answered by another manager
- **WHEN** the response queue of a task was deleted before its done message is sent
- **THEN** the manager logs it, deletes every object under `tasks/<task ID>/`, deletes the task message, and goes on with its other tasks

#### Scenario: The manager goes on
- **WHEN** the response queue of one task is missing, and another new task is in the shared input queue
- **THEN** the manager does not exit, receives the other task, and sends its done message as usual

### Requirement: An input file with no links

A task whose input file has no line with a link SHALL be finished at once: an empty summary file, a done message, and the task message deleted (0023).

#### Scenario: Only blank lines
- **WHEN** the input file of a task is `\n  \n`
- **THEN** no image task is sent, the summary file is empty, and the done message is sent

#### Scenario: An empty file
- **WHEN** the input file of a task has no bytes
- **THEN** the summary file is empty, and the done message is sent

### Requirement: A new task that is already active

If the manager receives a new task whose task ID is already active in it, it SHALL NOT split it again and SHALL NOT take another place; it SHALL keep the task and use the receipt handle of the new receive from then on (0022).

#### Scenario: The same task twice
- **WHEN** the message of an active task is received again by the same manager
- **THEN** no image task is sent again, the number of active tasks does not change, and the extensions and the final delete use the new receipt handle

### Requirement: A terminate message sent before the launch is ignored

A `terminate` message whose send time in SQS is before the manager's launch time SHALL be deleted and ignored (0008). On a local computer the launch time SHALL be the moment the manager process started, by the computer's clock (0022). On EC2 it SHALL be the `LaunchTime` of the manager's instance, by the AWS clock (0008, 0022). A message sent at the launch time itself SHALL count as sent after it.

#### Scenario: A terminate left from an earlier run
- **WHEN** a `terminate` message was sent to the shared input queue before the manager started, and the manager receives it
- **THEN** the manager deletes it, logs that it was ignored, and goes on receiving tasks

#### Scenario: The launch time is logged
- **WHEN** the manager has started
- **THEN** its log names its launch time, and no message was sent to any queue to get it

#### Scenario: A terminate sent while the instance boots
- **WHEN** a manager is launched on EC2, and a `terminate` message is sent after its instance was launched and before the manager process started
- **THEN** the manager shuts down by the procedure of a `terminate` sent after the launch

#### Scenario: A terminate sent before the instance was launched
- **WHEN** a `terminate` message was sent more than one second before the manager's instance was launched on EC2, and the manager receives it
- **THEN** the manager deletes it, logs that it was ignored, and goes on receiving tasks

### Requirement: A terminate message sent after the launch shuts the manager down

On a `terminate` message sent at or after its launch time, the manager SHALL start its shutdown, then delete the message (0008); the shutdown SHALL follow the one procedure of the `lifecycle-and-cleanup` spec: stop receiving from the shared input queue; finish the tasks it has, terminating its workers before their done messages; delete its worker queue and results queue; and exit with status 0 (P1 of `manager-core`, 0008).

#### Scenario: Terminate with no active task
- **WHEN** a manager with no active task receives a `terminate` message sent after it started
- **THEN** it deletes the message, deletes its worker queue and results queue, and exits with status 0

#### Scenario: Terminate with an active task
- **WHEN** a manager with one active task receives a `terminate` message sent after it started
- **THEN** it receives no new task, terminates its workers once every result of the task has arrived, then sends the done message of the task, deletes its queues and exits with status 0

#### Scenario: A second new task during the shutdown
- **WHEN** a new task is in the shared input queue while the manager is shutting down
- **THEN** the manager does not receive it, and it stays in the queue

### Requirement: A failed AWS call that may succeed later does not stop the manager

A failed call to SQS or S3 that is not a failure that will not change SHALL be logged, and the manager SHALL go on (0022): after a failed receive it SHALL wait 20 seconds; a failed summary file or done message SHALL be tried again 20 seconds later; a failed image task send SHALL give the task up and release its message.

#### Scenario: A failed receive
- **WHEN** a receive from the results queue fails after the SDK's retries with a server error
- **THEN** the manager logs it, waits 20 seconds, and receives again

#### Scenario: A failed done message
- **WHEN** sending the done message fails with a server error
- **THEN** the task stays active, its message is still extended, and the done message is sent again about 20 seconds later

#### Scenario: A failed image task send
- **WHEN** sending the image task of line 2 fails after the SDK's retries
- **THEN** the task is no longer active, its message is released, and its place is free

### Requirement: An input file that cannot be read ends the task with an error

If the input file of a new task does not exist in S3, the manager SHALL end the task at once with a done message that carries the error `input file not found: <bucket>/<key>` and no summary file. A read that fails with a failure that may succeed later SHALL release the task message; above 3 receives, the task SHALL end with `input file could not be read after 3 attempts: <exception class>` (0022).

#### Scenario: The key does not exist
- **WHEN** the manager receives a new task whose input file key does not exist
- **THEN** it sends no image task, sends a done message with that error to the response queue, and deletes the task message

#### Scenario: A read that fails once
- **WHEN** the read of the input file fails with a server error, and the task message has a receive count of 1
- **THEN** the task message is released, its place is freed, and no done message is sent

#### Scenario: A fourth receive
- **WHEN** the read fails again and the receive count of the task message is 4
- **THEN** a done message with the error of 3 attempts is sent, and the task message is deleted

### Requirement: A failure that will not change stops the manager

When its worker queue, its results queue or the shared input queue does not exist, or its credentials have expired, or AWS refuses its access, the manager SHALL stop every thread, log one message that names the reason, and exit with status 1 (0022). A missing response queue and an error of a receipt handle SHALL never be such a failure.

#### Scenario: The results queue was deleted
- **WHEN** a receive from the results queue fails with `QueueDoesNotExist`
- **THEN** the manager logs that the results queue does not exist and exits with status 1, without deleting any task message

#### Scenario: The shared input queue was deleted
- **WHEN** a receive from the shared input queue fails with `QueueDoesNotExist`
- **THEN** the manager logs that the shared input queue does not exist and exits with status 1

#### Scenario: Expired credentials
- **WHEN** a call fails with `ExpiredToken`
- **THEN** the manager logs that the credentials have expired and exits with status 1

#### Scenario: EC2 refuses a call
- **WHEN** a call to EC2 fails with `UnauthorizedOperation`
- **THEN** the manager logs that AWS refused its access and exits with status 1 (0020)

### Requirement: The manager's instance ID and launch time on EC2

On EC2 the manager SHALL get its instance ID from the instance metadata service, and its launch time from the `LaunchTime` of its instance in EC2, once, at startup (0022, "The source of the launch time on EC2").

#### Scenario: Startup on EC2
- **WHEN** a manager starts on EC2
- **THEN** its log names its instance ID and the `LaunchTime` of that instance as its launch time

### Requirement: The manager on a local computer

With `environment=local`, the manager SHALL write no tags, run no heartbeat thread and no scaling thread, launch and terminate no instance, read no "marked for shutdown" tag and never shut down with no clients, and take the start of its process as its launch time (0022, "The manager on a local computer"). A `terminate` message SHALL still shut it down.

#### Scenario: A local run
- **WHEN** the manager starts with `environment=local` and `credentials=profile`
- **THEN** it makes no call to EC2 and to the metadata service, and serves its tasks as before

#### Scenario: Terminate on a local computer
- **WHEN** a local manager receives a `terminate` message sent after its process started
- **THEN** it finishes its tasks, terminates no instance, deletes its queues and exits with status 0
