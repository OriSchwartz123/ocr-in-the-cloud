# instance-management Specification

## Purpose
Defines how the system's EC2 instances are launched, counted and tagged: the launch settings of every instance, the global instance cap and the per-manager worker cap, the client's check for an available manager, the manager's tags and heartbeat, and the manager's launching of workers.

## Requirements

### Requirement: Every instance is launched with the instance profile

Every instance that the system launches SHALL be launched with the instance profile `LabInstanceProfile`, from the machine image of the `ami.id` setting, with the instance type of the settings for its role (0009), with no key pair and no inbound rule (0024). No credentials, keys or session tokens SHALL be given to it in any form (0011).

#### Scenario: A manager is launched
- **WHEN** the client launches a manager
- **THEN** the launch request names `LabInstanceProfile`, the `ami.id` setting and the `manager.instance.type` setting, names no key pair, and carries no credential

#### Scenario: A worker is launched
- **WHEN** a manager launches a worker
- **THEN** the launch request names `LabInstanceProfile`, the `ami.id` setting and the `worker.instance.type` setting, names no key pair, and carries no credential

### Requirement: Shutdown from inside terminates the instance

Every instance that the system launches SHALL be launched so that a shutdown from inside the instance terminates it, and does not only stop it (0008).

#### Scenario: The shutdown behavior of a launch
- **WHEN** any instance is launched by the system
- **THEN** its launch request sets the instance-initiated shutdown behavior to terminate

### Requirement: The credit mode of a t3 instance

A manager of a t3 type SHALL be launched in standard credit mode, and a worker of a t3 type in unlimited credit mode (0024, "The CPU credit mode"). The launcher takes the credit mode from its caller, and SHALL set it only for a t3 type.

#### Scenario: A t3 manager
- **WHEN** a client launches a manager with `manager.instance.type=t3.small`
- **THEN** the launch request sets the credit mode to standard

#### Scenario: A t3 worker
- **WHEN** a manager launches a worker with `worker.instance.type=t3.small`
- **THEN** the launch request sets the credit mode to unlimited

#### Scenario: A type that is not t3
- **WHEN** an instance is launched with the type `t2.micro`, in either mode
- **THEN** the launch request sets no credit mode

### Requirement: One instance per launch request

Every launch request SHALL launch exactly one instance, and SHALL be made right after a count of the system's instances (0003).

#### Scenario: Two workers
- **WHEN** a manager launches 2 workers
- **THEN** it makes two launch requests, each for one instance, each after its own count

### Requirement: The tags are in the launch request

The tags that the launcher knows SHALL be set in the launch request itself, not by a later call (0002): on every instance `dsp-ocr:role` and `Name`; on a worker also `dsp-ocr:manager-id` with the ID of the manager that launches it; on a manager also `dsp-ocr:status=starting`, `dsp-ocr:heartbeat` with the launch time by the client's clock, `dsp-ocr:capacity` and `dsp-ocr:clients=1` (0002, "A manager that is starting").

#### Scenario: The tags of a worker
- **WHEN** a manager with the manager ID `M` launches a worker
- **THEN** the launch request has the tags `dsp-ocr:role=worker`, `dsp-ocr:manager-id=M` and `Name`, and no later call adds them

#### Scenario: The tags of a manager
- **WHEN** a client run with manager-clients-n 2 launches a manager
- **THEN** the launch request has the tags `dsp-ocr:role=manager`, `Name`, `dsp-ocr:status=starting`, a heartbeat time, `dsp-ocr:capacity=2` and `dsp-ocr:clients=1`

### Requirement: The user-data script

The user-data of every instance SHALL start exactly with `#!/bin/bash`, with nothing before it, and SHALL be sent base64-encoded (0009). It SHALL download the component's JAR from the `jars` folder of the bucket with the AWS CLI on every startup, and run it with `java -jar` and the component's arguments, with its output in `/var/log/dsp-ocr/<role>.log` (0009, 0011, 0024).

#### Scenario: The first bytes
- **WHEN** the user-data of a manager or of a worker is built
- **THEN** its decoded text starts with the 11 characters `#!/bin/bash` followed by a line break

#### Scenario: The JAR comes from S3
- **WHEN** the user-data of a worker is built
- **THEN** it downloads the worker JAR from the `jars` folder of the bucket of the settings with `aws s3 cp` before it runs it, and writes the output to `/var/log/dsp-ocr/worker.log`

### Requirement: After the process exits, the log is kept and the instance ends

After the component's process exits, with any status, the user-data SHALL upload the process's log to `logs/<role>-<instance ID>.log` in the bucket, and then shut the instance down, so that it terminates, also when the upload failed (0008, 0024). This SHALL hold for a manager and for a worker.

#### Scenario: The upload fails
- **WHEN** the process of an instance exits, and the upload of its log fails
- **THEN** the instance is still shut down, and becomes `terminated`

#### Scenario: A worker whose queue was deleted
- **WHEN** a worker on EC2 exits with status 1 because its worker queue no longer exists
- **THEN** its log is in S3, and its instance becomes `terminated`

#### Scenario: A manager after terminate
- **WHEN** a manager on EC2 exits with status 0 after a shutdown on `terminate`
- **THEN** its log is in S3, and its instance becomes `terminated`

### Requirement: The user-data carries no secret

The user-data of every instance SHALL contain only non-secret values: the settings, and the arguments that only the manager or only the worker knows (0011). It SHALL NOT contain a `credentials` argument, so that the component's only source of credentials is the instance profile (0009).

#### Scenario: No credentials argument
- **WHEN** the user-data of a manager or of a worker is built
- **THEN** it contains no `credentials=` argument and no access key, secret key or session token

### Requirement: The system's instances are counted before every launch

Before every launch, the launching component SHALL count the system's instances in EC2, those with the tag key `dsp-ocr:role`, in every state except `terminated`, `stopped` included, the client before it launches a manager and the manager before it launches a worker (0003). It SHALL NOT launch an instance that would make the count exceed the global instance cap.

#### Scenario: The cap is full
- **WHEN** the global instance cap is 9 and 9 of the system's instances are counted
- **THEN** no instance is launched

#### Scenario: One free slot
- **WHEN** the global instance cap is 9 and 8 of the system's instances are counted
- **THEN** at most one instance is launched

#### Scenario: A stopped instance is counted
- **WHEN** the global instance cap is 9, and the system has 8 running instances and 1 stopped instance
- **THEN** no instance is launched

#### Scenario: A terminated instance is not counted
- **WHEN** the global instance cap is 9, and the system has 8 running instances and 1 terminated instance
- **THEN** at most one instance is launched

### Requirement: An available manager

A manager SHALL count as available to a client when its instance is `pending` or `running` (a manager that the client just launched is `pending` for its first seconds), its status tag is `active` or `starting` and not `shutting-down`, it is not marked for shutdown, its heartbeat is live, and its current number of clients is less than its capacity (0002).

#### Scenario: A full manager
- **WHEN** the only manager is running, `active`, with a live heartbeat, and its number of clients equals its capacity
- **THEN** it does not count as available

#### Scenario: A manager that is shutting down
- **WHEN** the only manager is running with the status `shutting-down`
- **THEN** it does not count as available

#### Scenario: A manager marked for shutdown
- **WHEN** the only manager is running, `active`, with a live heartbeat and free capacity, and has `dsp-ocr:marked-for-shutdown`
- **THEN** it does not count as available, and the client launches a manager

### Requirement: The client judges the heartbeat by one read

The client SHALL read the managers' tags once, and SHALL judge a manager's heartbeat live when its time is within the last 90 seconds by the clock of the client's computer, within the last 3 minutes for a manager in `starting`, or ahead of that clock (0002).

#### Scenario: A recent heartbeat
- **WHEN** a client reads a manager whose heartbeat time is 40 seconds before the client's clock
- **THEN** its heartbeat is live, and the client reads the tags no second time

#### Scenario: An old heartbeat
- **WHEN** a client reads an `active` manager whose heartbeat time is 120 seconds before the client's clock
- **THEN** its heartbeat is not live, and the manager does not count as available

#### Scenario: A manager that is starting
- **WHEN** a client reads a manager in `starting` with capacity 2, 1 client, and a heartbeat time 120 seconds before the client's clock
- **THEN** its heartbeat is live, the manager counts as available, and no manager is launched

#### Scenario: A manager that never started
- **WHEN** a client reads a manager in `starting` whose heartbeat time is 4 minutes before the client's clock
- **THEN** its heartbeat is not live

#### Scenario: A heartbeat ahead of the clock
- **WHEN** a client reads a manager whose heartbeat time is 10 seconds after the client's clock
- **THEN** its heartbeat is live

### Requirement: The manager tags its own instance

At startup the manager SHALL tag its own instance with `dsp-ocr:manager-id` (its manager ID), `dsp-ocr:clients` (its real number of clients), `dsp-ocr:capacity` (manager-clients-n), `dsp-ocr:status=active`, and `dsp-ocr:heartbeat`, overwriting what the launching client set, SHALL keep the number of clients up to date, and SHALL write `dsp-ocr:status=shutting-down` when its shutdown starts (0002, 0008). The manager SHALL NOT write the "marked for shutdown" key (0008).

#### Scenario: Tags after startup
- **WHEN** a manager with `manager.clients.n=2`, launched as `starting` with `dsp-ocr:clients=1`, has started on EC2 and has no task
- **THEN** its instance has `dsp-ocr:role=manager`, its manager ID, `dsp-ocr:clients=0`, `dsp-ocr:capacity=2`, `dsp-ocr:status=active` and a heartbeat time of its own clock

#### Scenario: A task is received
- **WHEN** that manager receives a new task
- **THEN** its tag `dsp-ocr:clients` becomes 1

#### Scenario: The shutdown starts
- **WHEN** that manager starts its shutdown
- **THEN** its tag `dsp-ocr:status` becomes `shutting-down`, and the key `dsp-ocr:marked-for-shutdown` is not written by it

### Requirement: The heartbeat thread

A dedicated thread of the manager SHALL write the time of the manager's clock to its heartbeat tag every 30 seconds (0002). A failure to write it SHALL be logged and SHALL NOT stop the manager, unless it is a failure that will not change (0022).

#### Scenario: The value changes
- **WHEN** a manager runs for more than 60 seconds
- **THEN** its heartbeat time has changed at least once between two reads 30 seconds apart

#### Scenario: One failed update
- **WHEN** one update of the heartbeat fails with a failure that may succeed later
- **THEN** the failure is logged, and the next update is made 30 seconds later

### Requirement: The manager's target number of workers

The manager SHALL compute m = ceil(messages in its worker queue / worker-files-n), counting waiting and in-flight messages together, and target = min(m, the per-manager worker cap, k + free slots under the global instance cap), where k is the number of its workers in every state except `terminated`; and SHALL launch target − k workers when this is positive (0003).

#### Scenario: Below every cap
- **WHEN** worker-files-n is 12, the worker queue has 24 messages, the manager has no worker, the per-manager worker cap is 6, and 7 slots are free
- **THEN** the manager launches 2 workers

#### Scenario: Limited by the per-manager worker cap
- **WHEN** worker-files-n is 1, the worker queue has 24 messages, the manager has no worker, the per-manager worker cap is 6, and 8 slots are free
- **THEN** the manager launches 6 workers

#### Scenario: Limited by the free slots
- **WHEN** worker-files-n is 1, the worker queue has 24 messages, the manager has 1 worker, the per-manager worker cap is 6, and 1 slot is free
- **THEN** the manager launches 1 worker

### Requirement: When the target is computed

One scaling thread of the manager SHALL compute its target and launch its workers, every 30 seconds, and also when a job has sent the image tasks of a new task (0003). No two computations SHALL run at the same time.

#### Scenario: A new task
- **WHEN** a manager with no worker has sent the image tasks of a new task
- **THEN** its scaling thread computes the target and launches workers by it, without waiting for the next 30 seconds

#### Scenario: The periodic check
- **WHEN** a manager has had no new task for 30 seconds
- **THEN** its scaling thread computes the target again

### Requirement: A failed worker launch does not stop the manager

When launching a worker fails, the manager SHALL log the failure, go on with the workers it has, and try again at the next periodic check (0003), unless the failure is one that will not change (0022).

#### Scenario: The launch call fails once
- **WHEN** launching a worker fails with a failure that may succeed later
- **THEN** the manager keeps serving its tasks, and its next periodic check launches the worker

### Requirement: The worker's command line

The manager SHALL launch each worker with the six settings, `ocr.tessdata=/opt/tessdata`, the folder of `eng.traineddata` in the machine image, `queue.worker` and `queue.results` set to the URLs of its own worker queue and results queue, and `manager.instance` set to its own instance ID (0001, 0008, 0011, 0014). The value of `ocr.tessdata` SHALL contain no `\` (0014). The worker's `environment` SHALL NOT be passed.

#### Scenario: The arguments of a worker
- **WHEN** a manager on the instance `i-0abc` launches a worker
- **THEN** the worker's command line has the six settings of the manager, an `ocr.tessdata` path with no `\`, the URLs of the manager's worker queue and results queue, `manager.instance=i-0abc`, and no `environment`

### Requirement: The manager's command line

The client SHALL launch a manager with the six settings of its settings file and its own manager-clients-n and worker-files-n, as `manager.clients.n` and `worker.files.n` (0004, 0011).

#### Scenario: The arguments of a manager
- **WHEN** a client run with manager-clients-n 2 and worker-files-n 12 launches a manager
- **THEN** the manager's command line has the six settings of the client's settings file, `manager.clients.n=2` and `worker.files.n=12`

### Requirement: Scale-down with hysteresis

In every round of its scaling thread, the manager SHALL count the round as over when k − target is greater than the margin, 1 worker; after 3 consecutive rounds that are over, it SHALL shut down one worker, and start the count again (0003). A round that is not over SHALL reset the count. With no message in its worker queue, target is 0.

#### Scenario: A task has ended
- **WHEN** a manager has 3 workers, its worker queue is empty, and three consecutive rounds compute target 0
- **THEN** it shuts down one worker after the third round, and has 2

#### Scenario: Down to the margin
- **WHEN** a manager has 2 running workers and an empty worker queue, and 6 rounds pass
- **THEN** it shuts down one worker after the third round, keeps 1, and shuts down none after that

#### Scenario: Load returns
- **WHEN** two rounds are over, and the third computes a target that leaves k − target at most 1
- **THEN** no worker is shut down, and the count starts again

#### Scenario: The scaling round launches and shuts down in one place
- **WHEN** a scaling round runs
- **THEN** it either launches workers or counts toward a shutdown, never both, and no other thread launches or shuts down a worker

### Requirement: A worker that is shutting down

In the decision whether to scale down, k SHALL NOT count a worker that is `shutting-down` (0003, "Scale-down"). Everywhere else it SHALL still be counted, in every state but `terminated` (0003): in the scale-up's k, and among the system's instances against the global instance cap, so that no worker is launched into a slot that has not been freed yet.

#### Scenario: No second shutdown for a worker that is ending
- **WHEN** a manager has 2 workers and an empty worker queue, one of them `shutting-down`, and three more rounds pass
- **THEN** no further worker is shut down, because k for the scale-down is 1

#### Scenario: A worker that is ending still holds its slot
- **WHEN** the global instance cap is 4, the system has this manager, one `shutting-down` worker of it, and another manager with one worker, and this manager's worker queue has messages
- **THEN** the system's count is 4, the free slots are 0, and no worker is launched, so the system never has 5 instances

#### Scenario: The slot is freed only when the instance is terminated
- **WHEN** the global instance cap is 5, the system has the manager, one `running` worker, one `shutting-down` worker of this manager and one more instance, and the target is 2
- **THEN** no worker is launched while that worker is `shutting-down`, and one is launched in the first round after it is `terminated`

### Requirement: Which worker is shut down

On scale-down the manager SHALL terminate, never stop, one of its own workers: a `stopped` one if there is one, otherwise the one launched last (0003). Its images in flight SHALL return to the worker queue by their visibility timeout.

#### Scenario: A stopped worker
- **WHEN** the manager shuts down one worker, and one of its 3 workers is `stopped`
- **THEN** the stopped worker is terminated

#### Scenario: All running
- **WHEN** the manager shuts down one of 2 running workers
- **THEN** the one with the later launch time is terminated

### Requirement: The log is uploaded while the process runs

While the component's process runs, the user-data SHALL also upload its log to `logs/<role>-<instance ID>.log` every 30 seconds, so that an instance terminated from outside leaves its log up to its last 30 seconds; the upload after the exit SHALL still run (0024).

#### Scenario: A worker terminated by its manager
- **WHEN** a worker has run for 2 minutes and is terminated from outside
- **THEN** the bucket has `logs/worker-<instance ID>.log` with its output up to at most 30 seconds before the termination

#### Scenario: The script
- **WHEN** the user-data of a manager or of a worker is built
- **THEN** it starts the periodic upload before it runs `java`, stops it after `java` exits, and then makes the final upload and the shutdown
