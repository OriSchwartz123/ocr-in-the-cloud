# 0003 — Worker scaling and caps

- Status: accepted

## Context

The manager launches one worker for every worker-files-n messages, m − k new workers, and no more than 19 instances (assignment p. 2). In the AWS Academy environment: at most 9 running instances per region, excess instances are shut down, and 20 or more deactivate the account.

## Decision

- The assignment's formula: m = ceil(number of messages in the manager's worker queue / n). Waiting messages and in-flight messages are counted together, from all of the manager's tasks.
- target = min(m, per-manager worker cap, k + free slots under the global instance cap). Launch target − k.
- Computed when a new task arrives, and also in a periodic check.
- A configurable global instance cap: 9 in the AWS Academy environment, and at most 19 according to the assignment. Before every launch, all of the system's running instances are counted in EC2 — both by the manager before it launches a worker, and by the client before it launches a manager.
- A per-manager worker cap, derived from the global instance cap: the cap minus 3 — the manager itself, and a slot reserved for another manager and one worker of its own. In the current environment: 6.
- Scale-down with hysteresis: when, over a sustained period, more workers are running than required, shut down one worker, and leave a small margin in case more tasks arrive.
- When the cap is full and there is no available manager: the client reports that the system is full and that it should be tried again later, and exits.
- When launching a manager fails: the client reports that the launch failed and that it should be tried again later.
- When launching a worker fails: the manager continues with the workers it has, and retries at the next periodic check.

## Why

- A formula based on all the messages in the queue: the assignment says the manager "checks the SQS message count"; all of the manager's workers receive from the same queue, so the load is what is in the queue. In-flight messages are counted too, because otherwise the number drops while the workers receive.
- Checking against EC2 before launching: according to the Learner Lab Readme, excess instances are launched and then shut down, and 20 instances deactivate the account.
- A derived cap: with two managers, neither is left without workers, because the cap reserves a slot for a second manager and one worker of its own. Derived and not hard-coded, so that it updates if the cap changes.
- With three managers this holds only partly. The cap reserves a slot for one more manager, not for two: if the first manager has taken its full per-manager worker cap, a third manager may wait with no worker until the first one scales down. Correctness is not affected, since every task still finishes when the first manager's workers are shut down and their slots become free; only parallelism is. This is a known limitation, and it was decided to accept it.
- Hysteresis: saves money ("efficient", assignment p. 1) without shutting down and launching workers over and over. This is an addition beyond the assignment.

## Options considered and rejected

- m based on the new task only: a new task waits behind earlier tasks.
- A fixed cap of 2 workers per manager: does not limit the overall total, because the number of managers is not limited; and contradicts the formula.
- Hard-coded parameters instead of the values from the client: contradicts the requirement.
- Relying on the launch call failing: the instances are launched and only afterwards shut down.

## Consequences

- The formula uses approximate SQS counters, and this is sufficient for this purpose.
- With three managers in parallel (0015), a third manager may wait with no worker until the first one scales down. Accepted as a limitation of parallelism, not of correctness (see Why).
