# Tasks

Every task is first verified locally, with `mvnw.cmd clean verify`, which needs no AWS account, no credentials and no internet (assignment p. 5). Before running one module with `-pl`, run `mvnw.cmd install` first. A task marked **[AWS]** runs only afterwards, with the student's approval, using the credentials of the standard credentials file and the region from `config/app.properties`. Apply stops before the first **[AWS]** task and waits for that approval. A task marked **[AWS] [EC2]** launches an instance: apply stops before **every one** of them and waits for the student's approval (safety rule 5 of proposal.md). If an AWS test fails, stop and show the error; do not fix it alone. Never write a key in a command, a file or a log. When fixing a bug, write the test first and see it fail.

Safety rules in every task (proposal.md): nothing is deleted before the preview is printed and confirmed; no call on machine images or snapshots; `TerminateInstances` only, never `StopInstances`; the tests against AWS run the cleanup only with the prefix and the tag of their own run, never with `dsp-ocr-`, `dsp-ocr-test-` alone or `dsp-ocr:role`; at most 1 instance in a test, and never more than 19.

## 0. The answers

- [x] 0.1 Record the student's answers to Q1–Q9, and the approval of D3 and D5, in 0008, a new subsection "The cleanup script" in each section, with the reasoning and the rejected options; `docs/decisions/README.md`; "What exactly the cleanup script does." removed from `docs/open-questions.md` ("Verifying that no instance or file is left." stays); item 11 of `docs/roadmap.md`. No change to 0009 (Q1 is (a)) or to 0024 (Q4 is (a)). Verify: no document refers to Q1–Q9 as open, and every value used below has a decision. Done before apply, at the student's request.
- [x] 0.2 Bring proposal.md, design.md, the delta spec and this file into line with the answers: the requirements for the entry point and its argument, the confirmation, the 5 minutes, the order, every object of the bucket with the bucket kept, test buckets, both regions cleaned, a failed step; no `build-and-packaging` delta. Verify: `openspec validate cleanup-script --strict` passes, and no requirement refers to a question as open. Done before apply, at the student's request.

## 1. The shared code (design D2)

- [ ] 1.1 `Queues.urlsWithPrefix(prefix)` through the paginator, and `Queues.deleteQueueIfExists`; `FakeSqs.listQueues` filters by the prefix and pages if it does not already. Verify with `QueuesTest`: two queues with the prefix and one without give the two; a delete of a queue that is gone does not throw; any other error still does.
- [ ] 1.2 `Storage.keys(bucket, prefix)` through the paginator, `Storage.bucketExists`, `Storage.bucketsWithPrefix` and `Storage.deleteBucket`. Verify with `StorageTest` on `FakeS3` with a page size of 2: five keys come back in full, with the prefix `""` too; a bucket that does not exist gives false and creates nothing; two buckets with the prefix and one without give the two; a deleted bucket no longer exists.
- [ ] 1.3 **[AWS]** Run the new methods against AWS with `AwsTestRun`'s prefix, in `QueuesAwsTest` and `StorageAwsTest`. Verify: `mvnw.cmd -Paws-tests verify` passes for them, and `mvnw.cmd -Paws-leftovers verify` passes after.

## 2. The cleanup on the fakes (design D1, D3–D9)

- [ ] 2.1 The scope and the inventory (D1, D4): the selector of the instances, the queue prefix, the bucket of the settings and the prefix of test buckets, for two regions; the preview by folder; the empty bucket is not an item. Verify with a local test on `FakeEc2` and `FakeSqs` for each region and `FakeS3`: the scenarios of "The script shows a preview before it changes anything"; an instance without `dsp-ocr:role`, a queue named `orders` and a bucket named `photos` are not listed; a scope built for a test never has `dsp-ocr-`, `dsp-ocr-test-` alone or `dsp-ocr:role`.
- [ ] 2.2 The console and the confirmation (D7). Verify with a local test whose console gives the answers: "The script deletes only after an explicit confirmation" (all four scenarios: `y`, `yes`, `--yes`, end of input), with no terminate or delete call after a refusal; "Nothing of the system exists" asks nothing and gives status 0.
- [ ] 2.3 Terminating and waiting (D5), with a pause that does not wait. Verify: "The system's instances are terminated, never stopped" and "The script waits until every instance is terminated" (all scenarios: `shutting-down`, an instance added between the preview and the first round, the 5 minutes running out); `FakeEc2.stopRequests` stays empty.
- [ ] 2.4 The queues, the objects and the test buckets, in the order of D3 (D6). Verify: "The queues and the files are deleted only after the instances", "The system's queues are deleted", "Every object of the bucket is deleted, and the bucket stays", "The buckets of test runs are deleted and reported" and "Both regions are cleaned" (all scenarios).
- [ ] 2.5 The failures, the final report and the status (D4, D6, D8). Verify: "A failed step does not stop the others" (both scenarios), "The final report and the exit status" (all three, the third with a `FakeSqs` that still lists a deleted queue for one look), and "Expired credentials stop the script".
- [ ] 2.6 No image, no launch. Verify with a local test of a full confirmed run: "The script never deletes a machine image" and "The script launches no instance": the only EC2 calls recorded by `FakeEc2` are `DescribeInstances` and `TerminateInstances`, and any other call would throw.

## 3. The entry point (design D1, D7)

- [ ] 3.1 The second main class in `local-app`: the argument first, then `config/app.properties`, then the credentials check (0009), then the clients of both regions and the product's scope. Verify with a local test: "The cleanup script runs through the project's own code" (no credentials and an unknown argument make no call, status 1); after `mvnw.cmd clean verify`, `java -cp dist/local-app.jar <class> --bad` prints the usage line and exits with 1, `java -jar dist/local-app.jar` still prints the client's usage line, and every existing test of every module passes.
- [ ] 3.2 Add the command to the README's "How to run": when to run it (end of a session, between versions, 0008, 0012), the preview and `yes` or `--yes`, to download the logs from `logs/` first if they are needed, and to wait a minute before the next client (0008, "The cleanup script", Consequences). Update `docs/architecture.md`, "Cleanup script", to 0008. Verify: the command in the README is the one tested in 3.1, and the architecture text names the decisions.

## 4. On AWS (design D10)

- [ ] 4.1 **[AWS]** The cleanup with the scope of a test run, no EC2: the test creates two queues, a bucket with objects under `tasks/`, `jars/` and `logs/`, and a second bucket standing for a test bucket, all with `AwsTestRun`'s prefix, then runs the cleanup with `--yes`. Verify: its preview lists them, its final report is empty, its status is 0, the first bucket exists and is empty and the second is gone; the test deletes what is left in a `finally`, also when it fails, and `AwsLeftoversCheck` passes.
- [ ] 4.2 **[AWS] [EC2]** The cleanup terminates an instance: `Ec2TestRun` launches one instance with the run's tag (at most 1 instance in the region, by `checkBeforeLaunch`), and the cleanup with the run's scope terminates it and waits. Verify: the cleanup made no stop call, it went on only after the instance was `terminated`, and `Ec2TestRun.close` finds nothing in `us-east-1` and `us-west-2`; the time to `terminated` is recorded.
- [ ] 4.3 **[AWS]** The real system, with the student, at the end of a session: `java -cp dist/local-app.jar <class>`, and answer anything but `yes`; then run it again and type `yes`. Verify: the first run deleted nothing and exited with 1; the second listed and removed everything of the system, the bucket of the settings is left empty, its final report is empty, its status is 0, and the console shows that `ocr-base-v2` still exists. If anything fails, stop and show the error.
- [ ] 4.4 Record 4.1–4.3 in `docs/experiments/cleanup.md`: the commands, what the preview listed, the times, the final reports and the statuses. Verify: the record exists, and every number in it comes from an output of the runs.

## 5. Documents

- [ ] 5.1 Update item 11 of `docs/roadmap.md` (what was done), `docs/glossary.md` if a new term was used, and `docs/open-questions.md` (any new item that the runs raised). Verify: no document refers to a question of this change as open.

## Workflow follow-up

- Archive the change only when the student asks for it.
