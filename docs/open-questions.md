# Open questions

Questions that are still open. A change in OpenSpec states which item here it closes, if any. Terms follow `docs/glossary.md`.

## Ask in class

- A cap of 9 in one region, or deployment across two regions?

## Verify in the lab or in the documentation

- The size limit of an SQS message.
- A limit on the number of queues in the account.
- How quickly a tag update becomes visible to everyone.
- Whether the task of a manager that was terminated from outside returns to the shared input queue exactly when its visibility timeout ends (E3 of `scaling-and-lifecycle`, `docs/experiments/ec2-lifecycle.md`). The hypothesis: it did (manager 2 started the task 55 seconds after the crash, inside the 40 to 60 seconds that the extension every 20 seconds allows), and the poll that saw it visible after 6 seconds was noise of the approximate counters of SQS. Not verified: the last extension is in no log.
- The worker's watch on its manager by three reads with no change of the heartbeat, while the manager's instance is still alive (for example a process that is killed or stuck). Tested on the fakes only: `TerminateInstances` ends the instance, which the watch sees at its first read.
- A crash of a manager before it received its task: not tested on EC2.

## Local application

- An input path with characters that are not allowed on Windows throws an uncaught exception in `LocalAppArguments` (`Path.of` throws `InvalidPathException`). To fix: make it a normal argument error, as `local-app-local` already does for `outputFileName`. This is code from `project-skeleton`.

## Infrastructure

- What exactly the cleanup script does.

## Testing and submission

- Local testing of each component.
- Testing two clients in parallel on EC2, and 2 and 3 managers in parallel (0015). Two clients in parallel on one computer is in `local-integration` (P4 of its proposal).
- Measuring the run time on the sample file.
- Verifying that no instance or file is left.
- Phrasing the scalability for the README.
