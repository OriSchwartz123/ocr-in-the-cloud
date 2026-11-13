# 0008 — Lifecycle, terminate and recovery

- Status: accepted

## Context

Managers start up and shut down dynamically. The `terminate` in the assignment is defined as though there is one manager (assignment p. 2). Managers can crash. In the AWS Academy environment, instances are stopped at the end of a session and restarted in the next session.

## Decision

- A manager with no clients shuts down: marks "shutting-down" in its tag → stops receiving from the input queue → terminates its workers → deletes its worker queue and results queue (not the clients' response queues) → terminates itself.
- `terminate`: the client sends a `terminate` message, and in addition tags all manager instances as "marked for shutdown". Each manager checks its tag while updating the heartbeat. A manager that receives a shutdown request acts according to the assignment p. 2: stops accepting new tasks, waits for the workers to finish and terminates them, sends responses for the tasks it received, and terminates itself. After the shutdown, a new client can launch a new manager, as usual.
- A manager that receives a `terminate` message that was sent before its instance was launched deletes the message and ignores it. The comparison is between the send time of the message in SQS and the launch time of the instance in EC2, and both are by the AWS clock.
- Manager crash: the task message stops being extended, returns to the shared queue, and another manager takes it. Work that the dead manager has already done is lost.
- Safety net for the client: while it waits for a response, it checks from time to time that there is at least one live manager. If there is none, it launches a manager, subject to the cap.
- A worker that discovers that its manager's heartbeat is dead: deletes that manager's worker queue and results queue and terminates itself immediately, without finishing the current work. An error on deleting a queue that has already been deleted is ignored.
- Every instance is launched so that a shutdown from inside terminates it, and does not only stop it (`instanceInitiatedShutdownBehavior`).
- A cleanup script at the end of every session: terminates all instances with the system's tags, and deletes the system's queues and files.

## Why

- Shutdown with a shared input queue: a manager that stops receiving does not lose tasks — they stay in the queue for another manager.
- `terminate` via tags: with a shared input queue, the message reaches only one manager. Tags reach everyone without an additional queue.
- Ignoring a `terminate` message sent before the instance was launched: after `terminate`, all the managers shut down thanks to the tag, and the message itself may remain in the shared queue; without this rule, a new manager that starts up later would shut itself down immediately.
- Recovery via SQS: this is the visibility timeout mechanism, with no need for the client to track anything.
- Safety net: tasks in the shared queue with no live manager at all, for example after `terminate` or if all the managers crashed, will not get stuck.
- A worker that terminates itself immediately: the task returns to the input queue and will be reprocessed by another manager with workers of its own, and a result sent to the queue of a dead manager would not be read.
- Termination and not stopping, and a cleanup script: according to the Learner Lab Readme, instances that were stopped are restarted automatically in the next session, without the software on them necessarily running.

## Options considered and rejected

- A "system-wide shutdown" that blocks launching new managers: will be documented as a possible improvement.
- A control queue per manager for passing `terminate`: returns to the complexity we gave up.
- `terminate` only via tags: the assignment describes a message to the manager (assignment p. 2).
- A fixed timeout at the client: a large file can take a legitimate amount of time.
- Code that cleans up at the moment of a crash: does not run in hard failures, such as an instance that was stopped or a process that was killed.
- A Reset of the lab: deletes everything and does not restore the budget.

## Consequences

- After `terminate`, a new client can launch a new manager.
- Tasks of a manager that crashed are processed from the beginning, that is, there is work that is lost.
- The client's safety net and the heartbeat check at the workers add calls to EC2.
- The cleanup script must be remembered and run at the end of every session.
