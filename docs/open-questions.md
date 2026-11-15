# Open questions

Questions that are still open. A change in OpenSpec states which item here it closes, if any. Terms follow `docs/glossary.md`.

## Ask in class

- A cap of 9 in one region, or deployment across two regions?

## Verify in the lab or in the documentation

- The size limit of an SQS message.
- A limit on the number of queues in the account.
- How quickly a tag update becomes visible to everyone.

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
