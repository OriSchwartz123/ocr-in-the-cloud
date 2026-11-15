# Possible improvements

Improvements that are not part of the current design. To be used by the README. Terms follow `docs/glossary.md`.

- A waiting queue for clients when the system is full, from which managers receive in order of arrival.
- Automatic retry by the client when the system is full or when a launch failed.
- A "system-wide shutdown" that blocks launching new managers after `terminate`, using a flag file in S3.
- Saving the manager's state in S3, so that a replacement manager continues from the same point instead of starting over.
- Sending and receiving several messages in one call. For example, the manager sends one `SendMessage` per line of an input file (0022); `SendMessageBatch` sends 10 per call.
- A check of the receive count of a new task at the manager, against a task that crashes every manager that receives it (0022).
- Deployment across two regions, with a cap of 18 instances.
- Merging duplicate links within a task.
- A timeout at the client that grows with the number of lines in the input file, instead of a fixed one: the client reports that the task did not finish and exits, after deleting its response queue and its task folder. It protects against a task that never finishes because one of its messages failed to decode and was deleted (0012). 0008 rejected a fixed timeout because a large file can take a legitimate amount of time; a timeout proportional to the number of lines answers that reason.
- Limiting the width of the images in the HTML output, so that a large image does not stretch the page. The course's example output does not limit it, so it was not done.
- Resuming a client that crashed: a way to tell the client which task to continue, such as an optional argument with the task ID, or a state file kept by the client. The assignment's command line is fixed, so today a client that crashed is run again as a new task, and the cleanup script deletes what it left (0020).
- Launching a manager from the client's safety net only when there are messages waiting in the shared input queue, so that a client whose task is running at a manager that was marked for shutdown does not launch a manager that is not needed (0002, 0008). The problem with it: a `terminate` message also waits in that queue, and a task that the marked manager holds is invisible, not waiting, so a count of waiting messages alone does not tell a task that needs a manager from a `terminate` that does not.
- Taking the boot time of a worker into account when the manager decides how many workers to launch (0003). The formula, m = ceil(messages / n), counts the messages at the moment of the decision, and not the time that a worker takes to start (about 25 seconds from the launch of its instance to the start of its process) against the rate at which the images are processed. In the real run on the sample file with n = 5 (`docs/experiments/final-run.md`), 24 images were processed in 8 seconds by two workers, and three of the five workers started after the work was finished and were terminated with no image. A possible improvement: estimate the processing time of the messages against the boot time before launching, and launch only the workers that would start in time to take part.
