# Spec Delta

## ADDED Requirements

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

## MODIFIED Requirements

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

### Requirement: The worker's command line

The manager SHALL launch each worker with the six settings, `ocr.tessdata=/opt/tessdata`, the folder of `eng.traineddata` in the machine image, `queue.worker` and `queue.results` set to the URLs of its own worker queue and results queue, and `manager.instance` set to its own instance ID (0001, 0008, 0011, 0014). The value of `ocr.tessdata` SHALL contain no `\` (0014). The worker's `environment` SHALL NOT be passed.

#### Scenario: The arguments of a worker
- **WHEN** a manager on the instance `i-0abc` launches a worker
- **THEN** the worker's command line has the six settings of the manager, an `ocr.tessdata` path with no `\`, the URLs of the manager's worker queue and results queue, `manager.instance=i-0abc`, and no `environment`
