# Proposal

## Why

Nothing in the system removes what is left at the end of a session: instances that are stopped by the environment come back in the next session without their software (0008, `docs/experiments/aws-environment-test.md`), the shared input queue is deleted by no component (0001), and the files of a client that crashed, the JARs and the logs stay in the bucket (0006, 0020, 0024). Until now every leftover was found in the console and deleted by hand. This is item 11 of `docs/roadmap.md`: the cleanup script, run at the end of every session (0008), and between versions, before new JARs are uploaded, so that components of different versions never run together (0012).

## What Changes

- **A cleanup script** that runs on the student's computer through the project's own Java code, since there is no AWS CLI on the computer (0009): a second main class in `local-app.jar`, run as `java -cp dist/local-app.jar <class> [--yes]` (0008, "The cleanup script"; Q1).
- **Preview first (the student's requirement 1).** The script first lists everything of the system that it is going to terminate or delete, in both regions, and changes nothing. It deletes only when the user types exactly `yes`, or when it was started with `--yes`. Any other answer, or no console, deletes nothing and ends with status 1 (Q2).
- **The instances (0002, 0003, 0008; requirement 3).** Every instance with the system's tag key `dsp-ocr:role`, in every state but `terminated` (`stopped` included), is terminated, never stopped, and the script waits until every one of them is `terminated`, for up to 5 minutes (Q8). Each check reads the instances again, so an instance launched after the preview is terminated too (D5).
- **The queues (0001).** Every queue whose name starts with `dsp-ocr-`: the shared input queue `dsp-ocr-input` (only the cleanup script deletes it, 0001), response queues of clients that crashed, worker and results queues of managers that crashed, and queues that a test run left.
- **The files (0006, 0024).** Every object in the bucket of the settings: `tasks/`, `jars/` (Q3) and `logs/` (Q4). The bucket itself stays, empty (Q5). Buckets that test runs left, `dsp-ocr-test-*`, are deleted with their objects and reported (Q6).
- **Both regions (requirement 4).** `us-east-1` and `us-west-2` get the same treatment, whatever region the settings name (Q7).
- **The order:** the instances and the wait, then the queues, then the files, then the final report (D3).
- **A failed step** does not stop the others; at the end the script reports every failure and exits with status 1 (Q9). Expired credentials stop it at once (0020).
- **The machine image is never deleted (requirement 2).** The script makes no call on machine images or snapshots at all, so `ocr-base-v2` (0024) cannot be deleted by it.
- **The final report (requirement 5).** At the end, the script lists again what of the system is left, in both regions, and exits with status 0 if nothing is left, otherwise 1.
- **It launches nothing.** The script only terminates instances, so it cannot raise the number of instances, and the global instance cap and the limit of 19 are not at risk.

### Safety rules of this change (given by the student, no exceptions)

1. The script deletes nothing before the preview is printed and confirmed (requirement 1).
2. No call on machine images or snapshots, in the code or in the tests (requirement 2).
3. `TerminateInstances` only, never `StopInstances` (requirement 3).
4. The tests against AWS never run the script on the system's real names: they give it the prefix and the tag of their own run (the project's rule for AWS tests). Running it on the real system is a task of its own, with the student, at the end of a session.
5. Before every task that launches an instance, apply stops and waits for the student's approval. These tasks are marked **[AWS] [EC2]** in `tasks.md`.

## Capabilities

### New Capabilities

- None. The roadmap puts the cleanup script in `lifecycle-and-cleanup` (`docs/roadmap.md`, "Planned capabilities").

### Modified Capabilities

- `lifecycle-and-cleanup`: new requirements for the cleanup script: how it runs, the preview and the confirmation, what is terminated and deleted, waiting for `terminated`, both regions, machine images never touched, a failed step, and the final report with its exit status.
- `build-and-packaging` does not change: Q1 adds no module and no JAR.

## Impact

- Code: a new main class and the cleanup class in `local-app`, with local tests on the existing fakes `FakeEc2`, `FakeSqs` and `FakeS3` of `common`'s test JAR; small additions to `Queues` and `Storage` in `common` (listing queues by prefix, listing keys, listing and deleting buckets).
- AWS: deletes the shared input queue, so a client started within 60 seconds after the script fails to create it again (SQS refuses a name that was deleted in the last 60 seconds). The README's "How to run" says to wait a minute (0008, "The cleanup script", Consequences).
- Docs: the answers are recorded in 0008 ("The cleanup script"); the item "What exactly the cleanup script does." was removed from `docs/open-questions.md`; the README gets the command; the runs on AWS are recorded in `docs/experiments/cleanup.md`.

## Out of scope

- Machine images and their snapshots, `ocr-base-v1` included: never touched (requirement 2). Deleting `ocr-base-v1` by hand is the student's choice, outside this change.
- Clients and managers that run on the student's computer (`environment=local`). The script does not stop processes; a local manager whose queues are deleted stops by itself (0022), and a waiting client whose response queue is deleted stops (0020). The script is meant to run when no client is running.
- Anything that is not the system's: instances without the tag key `dsp-ocr:role`, queues whose names do not start with `dsp-ocr-`, and buckets other than the one in the settings and those named `dsp-ocr-test-*`.
- Downloading the logs: whoever needs a log downloads it before the cleanup (Q4).
- Security groups, key pairs and IAM: the system creates none (0009).
- Running the script automatically (at the end of a client run, or on a schedule): the assignment and 0008 make it a step the user runs.

## Decisions and answers

- Implements: 0008 ("A cleanup script at the end of every session", and its new subsection "The cleanup script"), 0001 (the shared input queue deleted only by the script; orphaned queues by the prefix `dsp-ocr-`), 0006 ("The cleanup script deletes whatever remains"), 0024 (`logs/`, which "the cleanup script must delete"), 0012 (the script between versions), 0002 and 0003 (which instances are the system's).
- Closes in `docs/open-questions.md` (removed there, task 0.1): "What exactly the cleanup script does." (Infrastructure). "Verifying that no instance or file is left." (Testing and submission) stays open: the student did not close it here.
- The student's answers, on 2026-11-15, all recorded in 0008, "The cleanup script":
  - Q1: (a), a second main class in `local-app.jar`, with no wrapper script.
  - Q2: the confirmation (a), exactly `yes`; the argument (a), `--yes`; a refusal (i), nothing deleted and status 1, because the system was not cleaned.
  - Q3: (a), delete `jars/`, by 0006; the client uploads the JARs again in the next run.
  - Q4: (a), delete `logs/`, by 0024; whoever needs the logs downloads them before the cleanup.
  - Q5: (b), keep the bucket, empty: 0006 speaks of what remains in the bucket, and the name of a bucket is not always available at once to be created again.
  - Q6: (a), delete the test buckets `dsp-ocr-test-*`, and report them.
  - Q7: (a), clean the region that is not in the settings too: an instance of the system there is a fault, and costs money.
  - Q8: (a), up to 5 minutes, then a report and status 1.
  - Q9: (a), go on with the other steps, report every failure at the end, and exit with status 1.
  - D3 (the order) and D5 (each check reads the instances again) of the design: approved.
  - The 60 seconds before `dsp-ocr-input` can be created again: into the README, as proposed.
- One detail that follows from the answers and from the client: every non-zero status of the script is 1, a usage error included, as the client returns 1 on any failure (spec `local-application`). Nothing is open in this change. The questions are kept below as they were asked, with their options.

### Q1. How the script is started (requirement 6)

- Context: there is no AWS CLI on the computer (0009). The project has four modules, and `dist/` holds three JARs (0009, specs `build-and-packaging` "Four modules" and "The three JARs are copied to dist"). The command line of `local-app.jar` is the assignment's, four or five arguments (spec `local-application`). The script needs what the client already has: `config/app.properties` (the bucket and the region) and the credentials file (0009).
- (a) A second main class in the module `local-app`, for example `dsp.ocr.localapp.Cleanup`, run as `java -cp dist/local-app.jar dsp.ocr.localapp.Cleanup`. Optionally, a short wrapper at the root of the repository (`cleanup.cmd`, and `cleanup.sh`) that runs this command. Pros: no new module, no decision changes; the same JAR, settings file and credentials as the client. Cons: a longer command (unless the wrapper); the client's JAR carries a second role.
- (b) A fifth module `cleanup` with its own `dist/cleanup.jar`, run as `java -jar dist/cleanup.jar`. Pros: a short command, and a module per role. Cons: changes 0009 and two requirements of `build-and-packaging`; one more shaded JAR of about 45 MB.
- (c) A word in the client's own command line, `java -jar dist/local-app.jar cleanup`. Pros: the shortest command. Cons: changes the assignment's command line and its requirements; an input file named `cleanup` becomes ambiguous.
- (d) A Maven profile, as `-Paws-leftovers` (`mvnw.cmd -Pcleanup verify`). Pros: nothing new in the product's JARs. Cons: needs the source and a build to clean up; it runs inside surefire, which has no console for the confirmation.
- Recommended: (a); whether to add the wrapper is part of the answer.
- **Answer: (a), with no wrapper.**

### Q2. The confirmation, the argument, and the exit status (requirements 1 and 5)

- Context: requirement 1 asks for an explicit confirmation or an argument that confirms in advance; requirement 5 asks for a non-zero status when anything of the system is left at the end.
- The confirmation: (a) the script asks the user to type `yes`, and deletes only on exactly `yes`; any other answer, or no console (the input is closed or redirected), deletes nothing. (b) `y` or `yes`, in any case. Pros of (a): a stray Enter or `y` does not delete the shared input queue. Cons: more typing.
- The argument: (a) `--yes`; (b) `confirm`, a word with no dashes, like `terminate` in the client. An unknown argument is a usage error, and nothing is called.
- The status when the user declines (nothing deleted, the system still there): (i) 1, the same as "something is left", which follows requirement 5 to the letter; (ii) a status of its own (for example 3), so that "declined" is told apart from "could not delete". Both are non-zero.
- Recommended: (a), `--yes`, and (ii).
- **Answer: (a), `--yes`, and (i): nothing deleted, status 1, because the system was not cleaned.**

### Q3. The `jars/` folder

- Context: 0006 says the script "deletes whatever remains". The client uploads `manager.jar` and `worker.jar` to `jars/` before it launches a manager, when they are missing or differ (0009), so deleting them never breaks a run. Together they are about 107 MB.
- (a) Delete it. Pros: the bucket is left with no file of the system; between versions (0012), the next client uploads the new JARs, with no question of which version is in S3. Cons: the next client run uploads about 107 MB before it launches a manager.
- (b) Keep it. Pros: the next run starts faster. Cons: something of the system stays in S3 at the end of the session, and the final report must not count it as left.
- Recommended: (a).
- **Answer: (a), by 0006; the client uploads them again in the next run.**

### Q4. The `logs/` folder

- Context: 0024, Consequences: "One more folder in the bucket, `logs/` (0006), which the cleanup script must delete." The logs of the instances are the only trace of a manager or a worker after its instance ends, and the experiments quote them.
- (a) Delete it, as 0024 says. Pros: follows the decision; nothing of the system is left. Cons: a log that was not read yet is lost.
- (b) Download every log to a local folder (for example `logs/` at the root of the repository, ignored by git), and then delete it. Pros: nothing is lost, and S3 is clean. Cons: more code and a local folder; a log may be large.
- (c) Keep it. Pros: nothing to build. Cons: contradicts 0024, which would have to be changed.
- Recommended: (b) if the logs are needed after a session, otherwise (a).
- **Answer: (a), by 0024; whoever needs the logs downloads them before the cleanup.**

### Q5. The bucket itself

- Context: 0006 creates the bucket in the client when it does not exist, with a unique name in the Global namespace. In `local-integration` the student kept the empty bucket and `dsp-ocr-input` (`docs/experiments/local-integration.md`). 0001 says the script deletes the shared input queue; no decision says what happens to the bucket.
- (a) Delete the bucket after it is empty. Pros: nothing of the system is left in the account. Cons: the name is free in the whole of AWS until the next client run creates it again (in practice no one takes it); the next client creates it again.
- (b) Keep the empty bucket. Pros: the name stays reserved; one call less in the next run. Cons: the account keeps a bucket of the system, and the final report must not count it as left.
- Recommended: (a) at the end of a session; this question also decides whether the answer is the same between versions (0012), where the bucket could stay.
- **Answer: (b), the bucket stays, empty, at the end of a session and between versions: 0006 speaks of what remains in the bucket, and the name of a bucket is not always available at once to be created again.**

### Q6. Buckets that a test run left

- Context: a test bucket is named `dsp-ocr-test-<run ID>` (0001; spec `build-and-packaging`, "The AWS tests leave nothing behind"), and `-Paws-leftovers` only reports it. The test queues are already covered by the prefix `dsp-ocr-` (0001). The test instances carry `dsp-ocr:role` (the launcher writes it), so they are already covered too.
- (a) Delete every bucket whose name starts with `dsp-ocr-test-`, with its objects. Pros: one tool removes every leftover of the system and of its tests. Cons: the script looks at buckets beyond the one in the settings.
- (b) Do not touch them; they stay for `-Paws-leftovers` and the console. Pros: the script touches one bucket only. Cons: a test leftover needs a second tool.
- Recommended: (a).
- **Answer: (a), and the script reports them.**

### Q7. The region that is not in the settings (requirement 4)

- Context: the system runs in one region (0009), the one in `config/app.properties`. Requirement 4 says the script checks both regions. Something of the system in the other region can be left only if the settings were changed between runs.
- (a) The same treatment in both regions: terminate and delete there too (instances by the tag key, queues by the prefix). Pros: one run leaves nothing anywhere. Cons: the script acts in a region the system does not use now.
- (b) Act in the region of the settings, and only report the other region; anything found there makes the status non-zero. Pros: the script never acts outside the system's region. Cons: a leftover there must be removed by hand, or by running the script with the other region in the settings.
- Recommended: (a).
- **Answer: (a): an instance of the system there is a fault, and it costs money.**

### Q8. How long the script waits for `terminated` (requirement 3)

- Context: an instance passes through `shutting-down`; in the tests on EC2 it took under a minute or two (`docs/experiments/ec2-lifecycle.md`). `Ec2TestRun` waits up to 5 minutes, checking every 10 seconds.
- (a) Up to 5 minutes, a check every 10 seconds, as `Ec2TestRun`; then the instances still not `terminated` are reported and the status is non-zero. Pros: the same values as the tests, already seen to be enough. Cons: none at this scale.
- (b) Up to 10 minutes. Pros: a slow termination does not fail the run. Cons: a stuck instance makes the user wait longer before learning of it.
- (c) No limit. Pros: never fails on time. Cons: a stuck instance makes the script hang.
- Recommended: (a).
- **Answer: (a); after the 5 minutes, a report and status 1.**

### Q9. A step that fails

- Context: the steps are the instances, then the queues, then the files (design, D3). A call can fail after the SDK's retries (0020), or the instances may not be `terminated` within the time of Q8. 0020 stops the client at the first failed cleanup step; the client is not the cleanup script.
- (a) Go on with every step, and let the final report show what is left, with a non-zero status. Expired credentials stop the script at once, since every later call would fail too. Pros: the most is removed in one run. Cons: deleting the files while an instance is still running may leave files that the instance writes again (the final report shows them).
- (b) Stop at the first failed step, and print what is left. Pros: the simplest, and never deletes files while an instance may still write. Cons: one failure leaves everything after it, and the script must be run again.
- (c) As (a), but skip the files when an instance is not `terminated`. Pros: the files are not deleted under a running worker. Cons: one more rule.
- Recommended: (c).
- **Answer: (a): go on with the other steps, report every failure at the end, and exit with status 1.**
