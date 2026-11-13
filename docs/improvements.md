# Possible improvements

Improvements that are not part of the current design. To be used by the README. Terms follow `docs/glossary.md`.

- A waiting queue for clients when the system is full, from which managers receive in order of arrival.
- Automatic retry by the client when the system is full or when a launch failed.
- A "system-wide shutdown" that blocks launching new managers after `terminate`, using a flag file in S3.
- Saving the manager's state in S3, so that a replacement manager continues from the same point instead of starting over.
- Sending and receiving several messages in one call.
- Deployment across two regions, with a cap of 18 instances.
- Merging duplicate links within a task.
