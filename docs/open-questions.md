# Open questions

Questions that are still open. A change in OpenSpec states which item here it closes, if any. Terms follow `docs/glossary.md`.

## Ask in class

- A cap of 9 in one region, or deployment across two regions?

## Verify in the lab or in the documentation

- The size limit of an SQS message.
- A limit on the number of queues in the account.
- How quickly a tag update becomes visible to everyone.

## Manager

- Turn on "Allow tags in instance metadata", so that the manager reads its "marked for shutdown" tag without a call to EC2? It is off by default (`docs/experiments/aws-environment-test.md`).

- For `scaling-and-lifecycle` (item 10): when the manager terminates a worker from outside (`TerminateInstances`), user-data does not run its last commands, so the worker's log is not uploaded to `logs/` and is lost; the same for a manager or a worker that the test or the cleanup script terminates. Found in `ec2-deployment` (task 8.2: the run of `t3.small` with the 10 MB image was ended by the test and left no log, `docs/experiments/ec2-measurement.md`). One option, not decided: user-data also uploads the log every 30 seconds while the process runs, to the same key (`logs/<role>-<instance ID>.log`), so that a terminated instance leaves its log up to the last 30 seconds; the measurement test already does this for its worker. The cost to weigh: one more S3 request per instance every 30 seconds, and a log that is overwritten by the final upload. Not decided.

## Local application

- An input path with characters that are not allowed on Windows throws an uncaught exception in `LocalAppArguments` (`Path.of` throws `InvalidPathException`). To fix: make it a normal argument error, as `local-app-local` already does for `outputFileName`. This is code from `project-skeleton`.

## Parameters

- The hysteresis values — threshold, time and margin.
- How long a manager stays with no clients before it shuts down. The same idea as the hysteresis: do not shut down immediately, because a new client may arrive a moment later.
- How often the client's safety net checks.

## Infrastructure

- What exactly the cleanup script does.

## Testing and submission

- Local testing of each component.
- Testing two clients in parallel on EC2, and 2 and 3 managers in parallel (0015). Two clients in parallel on one computer is in `local-integration` (P4 of its proposal).
- Measuring the run time on the sample file.
- Verifying that no instance or file is left.
- Phrasing the scalability for the README.
