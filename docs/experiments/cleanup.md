# The cleanup script (tasks 4.1 to 4.3 of `cleanup-script`)

Date: 2026-11-15. Region `us-east-1`, SDK 2.57.0, credentials from the standard credentials file. The script is `dsp.ocr.localapp.Cleanup`, run as `java -cp dist/local-app.jar dsp.ocr.localapp.Cleanup [--yes]` (0008, "The cleanup script").

## 4.1 and 4.2, with the scope of a test run (`CleanupAwsTest`, `mvnw.cmd -Paws-tests verify -pl local-app -Dtest=CleanupAwsTest`)

- Both tests passed (2 tests, 101.7 seconds). The cleanup ran with the queue prefix, the buckets and the tag of the test's own run, never with the system's names (`TestCleanupScope` refuses a scope without a run ID).
- 4.1, no EC2: the run's two queues (`-worker`, `-results`), a bucket with objects under `tasks/`, `jars/` and `logs/` (4 objects), and a second bucket `…-extra` with 1 object. The preview listed all of them; after `--yes` the queues, the 4 objects and the second bucket were deleted, the run's own bucket stayed, empty, and the final report said "Nothing of the system is left." (status 0).
- 4.2, one instance (`i-00d7376c969cccac5`, a worker-tagged `t3.small` of the run, `sleep 600` in its user-data): the cleanup terminated it and returned after it was `terminated`, 24 seconds in all, status 0, and `Ec2TestRun.close()` found nothing in `us-east-1` and `us-west-2`.
- `mvnw.cmd -Paws-leftovers verify` passed after both.

## 4.3, the real system, after the real run of `docs/experiments/final-run.md`

Before it (read only, with the input closed): nothing of the system but `dsp-ocr-input` (0 messages), `jars/` (2 objects) and `logs/` (20 objects), and no instance in either region. After the run on the sample file, `logs/` held 26.

1. **Answer `no`** (`echo no | …Cleanup`): the preview listed `dsp-ocr-input`, `jars/` (2 objects) and `logs/` (26 objects), and "The bucket … itself stays. No machine image is touched." Not confirmed: nothing was terminated or deleted. **Status 1.**
2. **Answer `yes`** (`echo yes | …Cleanup`), the same list: no instance to terminate ("Every instance is terminated."), the queue `dsp-ocr-input` deleted, 28 objects deleted (2 + 26), the bucket stays; "Nothing of the system is left." **Status 0.** 57.5 seconds in all, most of it the final report looking again at the deleted queue: SQS still lists a deleted queue for up to 60 seconds, and the script looks again every 10 seconds (design D6).

Checked afterwards, by separate reads: the machine image `ami-0247297c5341a7583` (`ocr-base-v2`) is `available`; no queue `dsp-ocr-*`; the bucket exists with 0 keys; no instance of the system in either region; and a third run with the input closed found "Nothing of the system was found in us-east-1 and us-west-2. Nothing to do." (status 0, no question asked).

## What this shows

- The preview changes nothing, a refusal gives status 1, and a confirmation removes exactly what the preview listed.
- The client that follows must wait about a minute before it creates `dsp-ocr-input` again (SQS), as the README says.
