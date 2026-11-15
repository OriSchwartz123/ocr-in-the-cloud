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

## Worker

- The worker's instance type: chosen after the measurement of `ec2-deployment` on `micro` and `small` (P3 of its proposal). The credit mode is decided: standard for every t3 instance (0024).

## Local application

- An input path with characters that are not allowed on Windows throws an uncaught exception in `LocalAppArguments` (`Path.of` throws `InvalidPathException`). To fix: make it a normal argument error, as `local-app-local` already does for `outputFileName`. This is code from `project-skeleton`.

## Parameters

- The hysteresis values — threshold, time and margin.
- How long a manager stays with no clients before it shuts down. The same idea as the hysteresis: do not shut down immediately, because a new client may arrive a moment later.
- How often the client's safety net checks.
- The final visibility timeout value for the worker queue, after measurement in `ec2-deployment` on the chosen instance type, together with the size limits of 0013 and the number of worker threads of 0021 (`worker-loop` proposal, P1).

## Infrastructure

- What exactly the cleanup script does.

## Testing and submission

- Local testing of each component.
- Testing two clients in parallel on EC2, and 2 and 3 managers in parallel (0015). Two clients in parallel on one computer is in `local-integration` (P4 of its proposal).
- Measuring the run time on the sample file.
- Verifying that no instance or file is left.
- Phrasing the scalability for the README.
