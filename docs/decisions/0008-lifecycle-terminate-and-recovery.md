# 0008 — Lifecycle, terminate and recovery

- Status: accepted

## Context

Managers start up and shut down dynamically. The `terminate` in the assignment is defined as though there is one manager (assignment p. 2). Managers can crash. In the AWS Academy environment, instances are stopped at the end of a session and restarted in the next session.

## Decision

- `terminate` at the client: the client sends a `terminate` message to the shared input queue, and in addition tags all manager instances as "marked for shutdown". The manager never writes to the "marked for shutdown" tag key; the client is the only one that writes to it. Each component writes only its own tag keys, so updates do not overwrite each other. One exception: the client that launches a manager sets four of the manager's keys once, in the launch request, before the manager exists (0002, "A manager that is starting").
- Manager shutdown. There are two kinds of shutdown: because of `terminate`, and because of no clients.
  - What triggers it:
    - Shutdown because of `terminate`:
      1. "Marked for shutdown" in its tag, which the manager sees in the heartbeat check.
      2. A `terminate` message that was sent after its instance was launched. The manager deletes the message after it has started the shutdown, so that the message does not return to the queue.
    - Shutdown because of no clients:
      3. The manager has had no clients over a sustained period.
  - The procedure, the same for all three triggers:
    1. Marks "shutting-down" in its tag.
    2. Stops receiving from the shared input queue.
    3. Finishes the tasks it has already received, in the order of the assignment (assignment p. 2):
       1. Waits until all the results of the tasks it has received have arrived.
       2. Terminates its workers.
       3. Builds the summary files and sends the responses.

       In a shutdown because of no clients there are no such tasks, so steps 3.1 and 3.3 are empty.
    4. Deletes its worker queue and results queue (not the clients' response queues).
    5. Terminates itself.
  - After the shutdown: tasks that are still in the shared input queue wait there. If no live manager is left, the safety net of their clients launches a new manager. After `terminate`, a new client can also launch a new manager, as usual.
- A manager that receives a `terminate` message that was sent before its instance was launched deletes the message and ignores it. The comparison is between the send time of the message in SQS and the launch time of the instance in EC2, and both are by the AWS clock.
- Manager crash: the task message stops being extended, returns to the shared queue, and another manager takes it. Work that the dead manager has already done is lost.
- Safety net for the client: while it waits for a response, it checks from time to time that there is at least one live manager. If there is none, it launches a manager, subject to the cap.
- A worker that discovers that its manager's heartbeat is dead: deletes that manager's worker queue and results queue and terminates itself immediately, without finishing the current work. An error on deleting a queue that has already been deleted is ignored. The worker does not delete anything from S3.
- Every instance is launched so that a shutdown from inside terminates it, and does not only stop it (`instanceInitiatedShutdownBehavior`).
- A cleanup script at the end of every session: terminates all instances with the system's tags, and deletes the system's queues and files.

## Why

- Shutdown with a shared input queue: a manager that stops receiving does not lose tasks — they stay in the queue for another manager.
- Terminating the workers before building the summary files and sending the responses: after all the results have arrived the workers are no longer needed, and the summary and the sending are work of the manager alone. This way the workers do not run for nothing, and this is the order in the assignment (assignment p. 2).
- `terminate` via tags: with a shared input queue, the message reaches only one manager. Tags reach everyone without an additional queue.
- The tag alone is enough to reach all the managers. The `terminate` message to the shared input queue is kept only because the assignment defines that the client sends a termination message to the manager (assignment p. 2). Without that requirement, we would give it up, and with it the rule of send time versus launch time.
- Ignoring a `terminate` message sent before the instance was launched: after `terminate`, all the managers shut down thanks to the tag, and the message itself may remain in the shared queue; without this rule, a new manager that starts up later would shut itself down immediately.
- Recovery via SQS: this is the visibility timeout mechanism, with no need for the client to track anything.
- Safety net: tasks in the shared queue with no live manager at all, for example after `terminate` or if all the managers crashed, will not get stuck.
- A worker that terminates itself immediately: the task returns to the input queue and will be reprocessed by another manager with workers of its own, and a result sent to the queue of a dead manager would not be read.
- A worker that does not delete anything from S3: the task is reprocessed by another manager, with the same task ID and in the same folder, and the texts are overwritten by line number. Deleting would create a race with the new manager, and could delete the input file or texts that it has already written.
- Termination and not stopping, and a cleanup script: according to the Learner Lab Readme, instances that were stopped are restarted automatically in the next session, without the software on them necessarily running. Verified in the experiment: user-data runs only on the first launch of an instance, so an instance that the environment restarts in the next session comes up without its software running (`docs/experiments/aws-environment-test.md`).

## Options considered and rejected

- A "system-wide shutdown" that blocks launching new managers: will be documented as a possible improvement.
- A control queue per manager for passing `terminate`: one mechanism and a real message to each manager, and no need for the launch time rule; rejected because it adds a queue per manager, and the current design already works.
- Several `terminate` messages to the shared input queue, one per active manager: the queue does not direct a message to a specific manager; one manager can receive two and another none, and a full manager does not receive at all.
- `terminate` only via tags: the assignment describes a message to the manager (assignment p. 2).
- A fixed timeout at the client: a large file can take a legitimate amount of time.
- Code that cleans up at the moment of a crash: does not run in hard failures, such as an instance that was stopped or a process that was killed.
- A Reset of the lab: deletes everything and does not restore the budget.

## Consequences

- After `terminate`, a new client can launch a new manager.
- Tasks of a manager that crashed are processed from the beginning, that is, there is work that is lost.
- The client's safety net and the heartbeat check at the workers add calls to EC2.
- The cleanup script must be remembered and run at the end of every session.
