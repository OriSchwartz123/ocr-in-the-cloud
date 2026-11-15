# Spec Delta

## ADDED Requirements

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
