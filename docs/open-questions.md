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

## Worker

- The worker's instance type: chosen after the measurement of `ec2-deployment` on `micro` and `small` (P3 of its proposal). Measured on 2026-11-15 (`docs/experiments/ec2-measurement.md`): peak memory 315 to 361 MB on both types, so memory does not choose; the time differs between runs of one type by up to 10 times, more than between the types.
- The CPU credit mode of t3 instances: standard (the decision of 0024, now in force) or unlimited. Reopened by the student for task 8.4 of `ec2-deployment`; 0024 and the `Launcher` stay as they are until the student decides.
  - Facts (AWS documentation): a T3 instance gets **no launch credits**, so a new instance in standard mode starts with a balance of 0 and earns 12 credits an hour on a `t3.micro`, 24 on a `t3.small` and on a `t3.medium`; at a balance of 0 the CPU is limited to the baseline, 10% (micro) or 20% (small, medium) of each of its 2 vCPUs. In unlimited mode there is no limit, and the CPU above what the credits cover is billed as surplus credits, $0.05 per vCPU-hour (Linux), when the average over 24 hours is above the baseline; a terminated instance is billed for the surplus that it used. One credit is one vCPU-minute at 100%. ([credit concepts](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/burstable-credits-baseline-concepts.html), [standard and unlimited mode](https://docs.aws.amazon.com/AWSEC2/latest/UserGuide/burstable-performance-instances-unlimited-mode.html), [T3 page](https://aws.amazon.com/ec2/instance-types/t3/).)
  - Measured: the two `t3.micro` runs of the same work differ by 9.75 times in mean OCR (6,017 and 617 ms), which is the factor of a limit to 10% of the CPU; **but** both instances were new and started with a balance of 0, so the theory predicts two slow runs, and the second was fast. It is a hypothesis, not a finding; the CloudWatch metrics `CPUCreditBalance` and `CPUCreditUsage` of the two instances settle it (`docs/experiments/ec2-measurement.md`).
  - Estimated cost of unlimited for one run on the sample file (24 links, 1 manager `t3.small` for about 115 seconds and 1 worker `t3.medium` for about 90 seconds, from the full run of task 7.3): the instances themselves cost about $0.0017 (at $0.0208 and $0.0416 an hour, us-east-1, Linux: [AWS](https://aws.amazon.com/ec2/pricing/on-demand/)). The surplus is the CPU time above the credits earned in so short a life: about 1 to 2 credits for the worker (24 seconds of OCR on 2 threads plus the start of the JVM) and under 0.5 for the manager, that is **about $0.001 to $0.002 for the run**, about as much as the instances, so the run costs at most twice. For a sustained load a worker busy at 100% for an hour uses 120 credits and earns 24, a surplus of 96 credits, $0.08, on top of $0.0416: three times the instance. Six workers busy for an hour: about $0.5 extra. The account has a budget of $50, and exceeding it deactivates the account (`docs/aws-academy-constraints.md`). The estimate uses the public prices; the Academy's own accounting of them was not checked.
  - (a) Standard everywhere (0024 as it is): the cost never goes above the instance price; the price is speed that cannot be predicted: up to 5 to 10 times slower when the balance is 0, as in a new instance, and more images that pass the 5 minutes of 0021.
  - (b) Unlimited everywhere: the speed is the one of the CPU; the cost is the surplus above (about twice for short runs, three times for sustained load) and a run that is left running spends the budget faster; it needs the cleanup script and the shutdown from inside that already exist.
  - (c) Unlimited for the workers only, standard for the manager: the manager's CPU use is low, so standard costs it nothing in speed and keeps it at the instance price; the workers, which do the OCR, are not throttled.
  - (d) A setting that chooses the mode for a run (standard for the long measurements and the cleanup, unlimited for the run that is timed): the most control, and one more setting beyond the six of 0011 and one more thing to explain.
  - What changes if it is not (a): 0024 ("The CPU credit mode") and the line of `Launcher` that sets standard for a t3 type, the scenario "A t3 instance is launched in standard credit mode" of `instance-management`, and the tests of the launcher.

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
