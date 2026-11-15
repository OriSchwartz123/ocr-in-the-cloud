# lifecycle-and-cleanup Specification

## Purpose

Defines how the system's components end: `terminate` through the "marked for shutdown" tag, the manager's shutdown procedure and its three triggers, the worker that ends itself when its manager is dead, and the client's safety net that launches a manager when none is live. The details follow 0002, 0003, 0008 and 0024.

## Requirements

### Requirement: The client marks every manager at terminate

A client run with `terminate` SHALL, after it sends the `terminate` message, tag every manager instance in every state but `terminated` with the "marked for shutdown" key, `dsp-ocr:marked-for-shutdown`, whose value is its client ID (0008). It SHALL tag them even if sending the message failed, and SHALL NOT tag them after expired credentials (0020). No other component SHALL write this key (0008).

#### Scenario: Two managers
- **WHEN** a client with `terminate` ends its run, and the system has two managers, one `running` and one `pending`
- **THEN** both instances have `dsp-ocr:marked-for-shutdown` with the client's ID

#### Scenario: Sending the message failed
- **WHEN** a client with `terminate` fails to send the `terminate` message with a server error
- **THEN** it still marks every manager, and exits with status 1

#### Scenario: Expired credentials
- **WHEN** a client with `terminate` stops on expired credentials
- **THEN** it marks no manager, and makes no further call

### Requirement: A failure to mark the managers is reported

If reading the managers or tagging them fails, the client SHALL print that the managers were not marked for shutdown, with the reason, and exit with status 1 (0008). A system with no manager SHALL NOT be a failure.

#### Scenario: The tagging fails
- **WHEN** the tagging call fails after the SDK's retries
- **THEN** the client prints that the managers were not marked for shutdown, and exits with status 1

#### Scenario: No manager exists
- **WHEN** a client with `terminate` ends its run, and the system has no manager
- **THEN** it makes no tagging call, and its exit status is not changed by it

### Requirement: The manager reads its mark in every heartbeat round

On EC2, every heartbeat round of the manager SHALL read the tags of its own instance, and a "marked for shutdown" key SHALL start its shutdown (0008). The manager SHALL never write that key.

#### Scenario: Marked while it serves a task
- **WHEN** a manager with one active task finds `dsp-ocr:marked-for-shutdown` on its instance in a heartbeat round
- **THEN** it starts its shutdown, and logs the client ID of the mark

#### Scenario: Marked while it boots
- **WHEN** a manager instance is marked while it is `starting`, before its process runs
- **THEN** the manager starts its shutdown at its first heartbeat round

### Requirement: One shutdown procedure for three triggers

The manager SHALL start the same shutdown procedure on each of: the "marked for shutdown" tag; a `terminate` message sent at or after its launch time; and no clients for the no-clients time (0008). A second trigger during a shutdown SHALL change nothing.

#### Scenario: The tag and the message together
- **WHEN** a manager that is already shutting down because of its tag receives a `terminate` message sent after its launch
- **THEN** it deletes the message, and the shutdown goes on once

### Requirement: The shutdown marks the manager and stops receiving

At the start of its shutdown, the manager SHALL write `dsp-ocr:status=shutting-down` on its instance, and SHALL make no new receive from the shared input queue (0002, 0008).

#### Scenario: The status
- **WHEN** a manager on EC2 starts its shutdown
- **THEN** its instance has `dsp-ocr:status=shutting-down`, and no client counts it as available

#### Scenario: A task in the queue
- **WHEN** a new task is in the shared input queue while the manager is shutting down
- **THEN** the manager does not receive it, and it stays in the queue

### Requirement: A task received after the shutdown started is released

A new task that a receive returns after the shutdown has started SHALL be released at once (visibility timeout 0), not processed, and its place freed (0008).

#### Scenario: A long poll returns a task
- **WHEN** a receive that began before the tag was read returns a new task after the shutdown has started
- **THEN** the manager sends no image task for it, and releases its message, so that another manager can receive it

### Requirement: The shutdown finishes the received tasks in the order of the assignment

During its shutdown the manager SHALL wait until every result of every task it has received has arrived, then terminate all its workers, then write the summary files and send the done messages, in this order (0008). A task that is complete earlier SHALL NOT send its done message before the workers are terminated.

#### Scenario: Two tasks
- **WHEN** a manager shuts down with two active tasks, and task A gets its last result before task B
- **THEN** no summary file is written until B's last result arrives; then every worker of the manager is terminated; then both summary files are written and both done messages sent

#### Scenario: No task
- **WHEN** a manager with no active task shuts down
- **THEN** it terminates its workers, and writes no summary file and sends no done message

### Requirement: The manager terminates all its workers

To terminate its workers, the manager SHALL terminate, never stop, every instance with `dsp-ocr:role=worker` and its own `dsp-ocr:manager-id`, in every state but `terminated` (0008). The scaling thread SHALL launch no worker after that.

#### Scenario: A stopped worker
- **WHEN** the manager terminates its workers, and one of its two workers is `stopped`
- **THEN** both are terminated

#### Scenario: Another manager's worker
- **WHEN** the manager terminates its workers
- **THEN** no worker of another manager is terminated

### Requirement: The heartbeat goes on during a shutdown

The manager's heartbeat thread SHALL keep writing the heartbeat during the shutdown, until its workers are terminated, so that its workers do not judge it dead (0002, 0008).

#### Scenario: A long shutdown
- **WHEN** a manager waits 3 minutes in its shutdown for the results of a task
- **THEN** its heartbeat time changes every 30 seconds during that wait, and no worker of it deletes its queues

### Requirement: The shutdown ends with the queues deleted and the instance terminated

After the done messages, the manager SHALL delete its worker queue and its results queue, not the clients' response queues, and exit with status 0, after which user-data uploads its log and terminates its instance (0008, 0024).

#### Scenario: The end of a shutdown on EC2
- **WHEN** a manager on EC2 has sent the done messages of its shutdown
- **THEN** its two queues no longer exist, its log is in `logs/manager-<instance ID>.log`, and its instance becomes `terminated`

### Requirement: A manager with no clients shuts down

A manager on EC2 that has had no active task for 5 minutes without a break, counted from its startup or from the moment its last task ended, SHALL start its shutdown (0008).

#### Scenario: Idle since startup
- **WHEN** a manager has received no task for 5 minutes since its startup
- **THEN** it starts its shutdown

#### Scenario: A task in between
- **WHEN** a manager had no task for 4 minutes, then received a task, which ended 2 minutes later
- **THEN** it does not shut down until 5 minutes have passed since that task ended

### Requirement: The worker watches its manager's heartbeat

A worker on EC2 SHALL read its manager's instance every 30 seconds, and SHALL judge the manager dead after three consecutive reads in which the heartbeat value did not change, without comparing it to its own clock (0002, 0008). The manager's status `shutting-down` SHALL NOT make it dead.

#### Scenario: A live manager
- **WHEN** the heartbeat value changes between two reads
- **THEN** the worker goes on, and counts no miss

#### Scenario: Three reads with no change
- **WHEN** one read has set the heartbeat value, and the next three consecutive reads find the same value
- **THEN** the worker judges its manager dead, and it does not before the third of those reads

### Requirement: A manager instance that has ended is dead at once

If its manager's instance is not found, or is `shutting-down`, `terminated`, `stopping` or `stopped` in EC2, the worker SHALL judge the manager dead at that read (0008).

#### Scenario: The manager was terminated
- **WHEN** the worker's read finds its manager's instance `shutting-down`
- **THEN** the worker judges its manager dead, without waiting for two more reads

### Requirement: A failed read of the heartbeat is not a miss

A read of the manager's instance that fails SHALL be logged and SHALL NOT count as a read with no change; a failure that will not change SHALL stop the worker as any other (0008, 0021).

#### Scenario: EC2 fails for two minutes
- **WHEN** every read of the manager's instance fails with a server error for two minutes, and the manager is alive
- **THEN** the worker logs each failure, deletes no queue, and goes on processing

#### Scenario: EC2 refuses the call
- **WHEN** the read fails with `UnauthorizedOperation`
- **THEN** the worker logs that AWS refused its access and exits with status 1

### Requirement: A worker whose manager is dead ends at once

A worker that judges its manager dead SHALL delete its manager's worker queue and results queue, ignoring an error of a queue that no longer exists, delete nothing in S3, not finish the images it is processing, and exit with status 1, after which user-data terminates its instance (0008, 0024).

#### Scenario: A dead manager
- **WHEN** a worker processing an image judges its manager dead
- **THEN** both queues of that manager no longer exist, no object in S3 was deleted, no result is sent for that image, and the worker exits with status 1

#### Scenario: Another worker already deleted the queues
- **WHEN** a worker judges its manager dead, and its manager's queues were already deleted
- **THEN** it ignores those errors and exits as usual

### Requirement: A local worker does not watch

With `environment=local`, the worker SHALL not watch any heartbeat and SHALL make no call to EC2 (0008).

#### Scenario: A local run
- **WHEN** the worker starts with `environment=local` and `credentials=profile`
- **THEN** it processes images as before, and makes no call to EC2

### Requirement: The client's safety net

While it waits for its done message, the client SHALL, at most once a minute, read the managers and check that at least one is live; if none is, it SHALL launch a manager as at startup, under the cap (0002, 0008). A live manager is `pending` or `running`, `active` or `starting`, with a live heartbeat by the client's rule (0002), and not marked for shutdown; its capacity does not matter.

#### Scenario: A full manager exists
- **WHEN** a waiting client finds one live manager whose number of clients equals its capacity
- **THEN** it launches no manager

#### Scenario: Every manager is dead
- **WHEN** a waiting client finds only a manager whose heartbeat is 3 minutes old
- **THEN** it uploads the JARs if needed, launches a manager marked `starting`, and goes on waiting

#### Scenario: The only manager is shutting down
- **WHEN** a waiting client finds only a manager with `dsp-ocr:status=shutting-down`
- **THEN** it launches a manager

#### Scenario: Not every round
- **WHEN** the waiting loop makes three receives within one minute
- **THEN** the managers are read at most once in that minute

### Requirement: A safety net launch that cannot be made

If the safety net cannot launch a manager, because the cap is full or the launch failed, the client SHALL log it and go on waiting, and the next check SHALL try again (0008). A failed read of the managers SHALL be a failed round of the waiting loop (0020).

#### Scenario: The cap is full
- **WHEN** the safety net finds no live manager, and the system's instances are at the cap
- **THEN** the client logs that the system is full, launches nothing, and keeps waiting

### Requirement: The task of a crashed manager is finished by another manager

When a manager's instance ends in the middle of a task, the task SHALL still be finished: its message returns to the shared input queue by its visibility timeout, the manager's workers end by their watch, and a live manager, or one the client's safety net launches, processes it again (0008).

#### Scenario: The manager's instance is terminated
- **WHEN** the only manager's instance is terminated from outside while its task is active
- **THEN** its workers delete its queues and end, the client launches a new manager, and the client receives a done message of that task

### Requirement: A round that the shutdown cuts short is not a failure

When a component closes one of its periodic threads (the manager's heartbeat or scaling thread, the worker's watch) while a round is running, the call that the interrupt aborts SHALL be logged as information that the round was cut short, and not as an error with a stack trace, and SHALL NOT stop the component (found in E4 of this change).

#### Scenario: A scaling round in the middle of a call to EC2
- **WHEN** the manager closes its scaling thread in its shutdown while a round is inside a call to EC2, and the call throws because of the interrupt
- **THEN** the manager's log has an information line that the round was cut short, and no error line for it

#### Scenario: A round that fails by itself
- **WHEN** a round of a periodic thread that is not being closed throws
- **THEN** the failure is logged as an error, as before

### Requirement: The cleanup script runs through the project's own code

The cleanup script SHALL be a second main class in `local-app.jar`, run with Java as `java -cp dist/local-app.jar <class> [--yes]`, and SHALL NOT need the AWS CLI (0008, 0009). It SHALL read the region and the bucket from `config/app.properties`, and the credentials only from the standard credentials file, as the client does (0009).

#### Scenario: A computer without the AWS CLI
- **WHEN** the script is started on a computer that has Java, the built `dist/local-app.jar`, `config/app.properties` and a credentials file, and no AWS CLI
- **THEN** it runs, and makes its calls to AWS through the SDK

#### Scenario: No credentials
- **WHEN** the script is started and the credentials file has no credentials for the profile
- **THEN** it prints that no credentials were found, names the profile, makes no call to AWS, and exits with status 1

#### Scenario: An unknown argument
- **WHEN** the script is started with an argument other than `--yes`, or with more than one argument
- **THEN** it prints its usage line, reads no settings, makes no call to AWS, and exits with status 1

#### Scenario: The client is unchanged
- **WHEN** `java -jar dist/local-app.jar` is run with no arguments
- **THEN** the client starts, as before, and prints its own usage line

### Requirement: The script shows a preview before it changes anything

Before it terminates or deletes anything, the script SHALL list everything of the system that it is going to terminate or delete, in both regions: each instance with its region, ID, state and role; each queue with its region and name; the folders of the bucket of the settings with their number of objects; and each test bucket. A run that is not confirmed SHALL change nothing.

#### Scenario: The preview
- **WHEN** the script is started, and the system has one `running` manager, the queue `dsp-ocr-input`, a task folder under `tasks/` and the two objects under `jars/`
- **THEN** it prints the instance, the queue, the task folder and `jars/` with 2 objects, and has made no call that terminates or deletes anything

#### Scenario: Nothing of the system exists
- **WHEN** the script is started, and nothing of the system exists in either region, and the bucket of the settings is empty
- **THEN** it prints that nothing of the system was found, asks for no confirmation, deletes nothing, and exits with status 0

### Requirement: The script deletes only after an explicit confirmation

After the preview, the script SHALL ask the user to type `yes`, and SHALL terminate and delete only if the answer is exactly `yes`, or if it was started with `--yes`, in which case it SHALL NOT ask. Any other answer, and a run with no console to answer from, SHALL delete nothing and end with status 1, because the system was not cleaned (0008).

#### Scenario: The user declines
- **WHEN** the preview lists an instance and a queue, and the user types `y`
- **THEN** the script terminates nothing, deletes nothing, and exits with status 1

#### Scenario: The user confirms
- **WHEN** the preview lists an instance and a queue, and the user types `yes`
- **THEN** the script goes on to terminate and delete

#### Scenario: Confirmed in advance
- **WHEN** the script is started with `--yes`
- **THEN** it prints the preview, does not ask, and goes on to terminate and delete

#### Scenario: No console
- **WHEN** the script is started without `--yes`, and its input is closed
- **THEN** it prints the preview, deletes nothing, and exits with status 1

### Requirement: The system's instances are terminated, never stopped

After confirmation, the script SHALL terminate every instance that has the tag key `dsp-ocr:role`, in every state but `terminated`, `stopped` included (0002, 0003, 0008). It SHALL NOT stop any instance, and SHALL NOT touch an instance without that tag key.

#### Scenario: A running manager and a stopped worker
- **WHEN** the system has a `running` manager and a `stopped` worker, and the run is confirmed
- **THEN** the script terminates both, and makes no stop call

#### Scenario: An instance that is not the system's
- **WHEN** the region has a `running` instance with no `dsp-ocr:role` tag, and the run is confirmed
- **THEN** the script neither lists nor terminates it

### Requirement: The script waits until every instance is terminated

After it has asked to terminate the instances, the script SHALL read the system's instances again every 10 seconds, ask to terminate any that is not `terminated` or `shutting-down`, and go on until none is left, for up to 5 minutes (0008). An instance that is not `terminated` after 5 minutes SHALL be reported with its ID and state, and the run SHALL end with status 1.

#### Scenario: Shutting down
- **WHEN** an instance is `shutting-down` at the first check and `terminated` at the next one
- **THEN** the script does not ask to terminate it again, and the step ends after the second check

#### Scenario: An instance launched after the preview
- **WHEN** a manager launches a worker after the preview, and before the script has finished waiting
- **THEN** the script terminates that worker too, and names its ID in its output

#### Scenario: Not terminated in time
- **WHEN** an instance is still not `terminated` 5 minutes after the first request
- **THEN** the script reports its ID and state, goes on with the other steps, and the run ends with status 1

### Requirement: The queues and the files are deleted only after the instances

The script SHALL delete the queues and the files only after the step of the instances has ended, by success or by its 5 minutes, so that an instance that is still running has had the most time to end before anything it writes to is deleted (0008).

#### Scenario: The order of the calls
- **WHEN** a confirmed run has an instance that becomes `terminated` at the third check, a queue and a task folder
- **THEN** no queue and no object is deleted before that third check

### Requirement: The system's queues are deleted

After confirmation, the script SHALL delete every queue whose name starts with `dsp-ocr-`: the shared input queue, response queues, worker queues, results queues, and the queues of test runs (0001). It SHALL NOT delete a queue whose name does not start with that prefix. A queue that no longer exists when it is deleted SHALL NOT be a failure.

#### Scenario: The shared input queue and an orphaned response queue
- **WHEN** `dsp-ocr-input` and `dsp-ocr-response-<task ID>` exist, and the run is confirmed
- **THEN** both are deleted

#### Scenario: A queue that disappears in the meantime
- **WHEN** a worker queue is in the preview, and its manager deletes it before the script does
- **THEN** the script does not count it as a failure

#### Scenario: A queue of another system
- **WHEN** a queue named `orders` exists in the region
- **THEN** the script neither lists nor deletes it

### Requirement: Every object of the bucket is deleted, and the bucket stays

After confirmation, the script SHALL delete every object in the bucket of the settings, under `tasks/`, `jars/`, `logs/` or any other key (0006, 0024). It SHALL NOT delete the bucket itself (0008). If the bucket does not exist, the script SHALL NOT create it, and this SHALL NOT be a failure.

#### Scenario: The folder of a client that crashed, the JARs and the logs
- **WHEN** the bucket has `tasks/<task ID>/input.txt`, `jars/manager.jar`, `jars/worker.jar` and `logs/worker-i-0abc.log`, and the run is confirmed
- **THEN** all four objects are deleted, and the bucket still exists, empty

#### Scenario: A bucket that does not exist
- **WHEN** the bucket of the settings does not exist
- **THEN** the script reports that there are no files, creates no bucket, and this is not a failure

### Requirement: The buckets of test runs are deleted and reported

After confirmation, the script SHALL delete every bucket whose name starts with `dsp-ocr-test-`, with all its objects, and SHALL name each one in its output (0008). It SHALL NOT touch any other bucket than these and the bucket of the settings.

#### Scenario: A bucket that a test run left
- **WHEN** the account has the bucket `dsp-ocr-test-1a2b` with two objects, and the run is confirmed
- **THEN** both objects and the bucket are deleted, and the output names the bucket

#### Scenario: A bucket of another system
- **WHEN** the account has a bucket named `photos`
- **THEN** the script neither lists nor touches it

### Requirement: Both regions are cleaned

The script SHALL look for, terminate and delete the system's instances and queues in `us-east-1` and in `us-west-2` alike, whatever region the settings name (0008). The preview and the final report SHALL name the region of each item.

#### Scenario: A leftover in the other region
- **WHEN** the settings name `us-east-1`, and `us-west-2` has a `stopped` worker and a queue `dsp-ocr-input`, and the run is confirmed
- **THEN** the preview lists both with the region `us-west-2`, the worker is terminated, and the queue is deleted

### Requirement: The script never deletes a machine image

The script SHALL make no call that deregisters a machine image or deletes a snapshot, so the machine image `ocr-base-v2` (0024), and every other machine image, is never deleted by it.

#### Scenario: A run that removes everything
- **WHEN** a confirmed run terminates instances that were launched from `ocr-base-v2`
- **THEN** the machine image `ocr-base-v2` and its snapshot still exist after the run, and the script made no call on images or snapshots

### Requirement: The script launches no instance

The script SHALL NOT launch, start or reboot any instance, so it can never raise the number of instances.

#### Scenario: Any run
- **WHEN** the script runs, confirmed or not
- **THEN** it makes no call that launches, starts or reboots an instance

### Requirement: A failed step does not stop the others

When a call fails after the SDK's retries, the script SHALL record the failure, with the item and the error's code, and SHALL go on with the other items and the other steps; at the end it SHALL report every failure and exit with status 1 (0008).

#### Scenario: A queue that cannot be deleted
- **WHEN** the deletion of one queue fails with a server error after the retries, and the run is confirmed
- **THEN** the other queues and the files are still deleted, and the final report names that queue and its error, with status 1

#### Scenario: Instances not terminated in time
- **WHEN** an instance is not `terminated` after 5 minutes
- **THEN** the queues and the files are still deleted, and the final report names the instance, with status 1

### Requirement: The final report and the exit status

At the end of a confirmed run, the script SHALL list again, in both regions, what of the system is left: instances in any state but `terminated`, queues with the prefix `dsp-ocr-`, objects in the bucket of the settings, and test buckets. The empty bucket of the settings SHALL NOT count as left. The script SHALL exit with status 0 if nothing is left and no step failed, and with status 1 otherwise.

#### Scenario: Everything removed
- **WHEN** every instance is `terminated` and every queue, object and test bucket was deleted
- **THEN** the script prints that nothing of the system is left, and exits with status 0

#### Scenario: Something is left
- **WHEN** the deletion of one object failed after the SDK's retries
- **THEN** the final report lists that object, and the script exits with status 1

### Requirement: A deleted queue that SQS still lists is looked at again

A queue that SQS still lists shortly after the script deleted it SHALL be looked at again, every 10 seconds for up to 90 seconds, before the final report counts it as left, since SQS may list a deleted queue for up to 60 seconds.

#### Scenario: A deleted queue that is still listed
- **WHEN** a deleted queue is still returned by the listing at the first look, and not at a later one
- **THEN** it is not reported as left

### Requirement: Expired credentials stop the script

If AWS answers that the credentials have expired, the script SHALL stop at once, print that the credentials expired and that the run must be repeated with new credentials, and exit with status 1 (0008, 0020).

#### Scenario: Expired in the middle of the run
- **WHEN** the credentials expire after the instances were terminated, at the first queue call
- **THEN** the script makes no further call, prints the message, and exits with status 1
