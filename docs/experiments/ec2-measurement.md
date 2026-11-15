# The measurement of `ec2-deployment` (tasks 8.1 to 8.3; D11, P3; 0007, 0013, 0021, 0024)

Date of part 1: 2026-11-15. Part 2 (EC2) is not done yet: tasks 8.2 and 8.3 wait for the student's approval, and the values of task 8.4 are decided after them.

## Part 1: the size limits, on the student's computer (task 8.1)

**A limitation (0013, "Measuring the size limits"):** these limits are measured on the student's computer (Windows 11, 24 CPUs, Java 25 running the Java 17 build), not on the instance type that runs the worker. On EC2 only the time per image and the memory are measured (part 2).

Method: `worker/src/test/java/dsp/ocr/worker/SizeLimitsMeasurementTest.java`, which runs only on request and is skipped by `mvnw.cmd clean verify`:

```
mvnw.cmd test -pl worker -Dtest=SizeLimitsMeasurementTest -Dmeasure.limits=true
```

Every case runs in a JVM of its own, as the worker's process would: one OCR engine (`TesseractEngine`, `eng.traineddata` of `tessdata`), the real `ImageDownloader` and `ImageProcessor`, an image served by the worker's `TestServer` (no internet) or the sample's own links (internet). The memory is the committed memory of the process (on Windows, its private bytes): after the engine is ready, and the largest value while the image is processed. **Every case was run twice** (the times differ between runs). The whole test took 503 seconds.

### The limits

| Image | Run | Outcome | Download | OCR | Memory added by the image |
|---|---|---|---|---|---|
| text image 600x200, 2 KB (a sample-like image) | 1 / 2 | success (5 characters) | 61 / 40 ms | 23 / 23 ms | 5 MB |
| noise PNG 3200x3200 = 10,250,132 bytes (just **under** 10 MB = 10,485,760) | 1 / 2 | success (38,548 characters of noise) | 95 / 102 ms | **231,886 / 230,883 ms (3.9 minutes)** | **732 / 727 MB** |
| noise PNG 3300x3300 = 10,900,672 bytes (**over** 10 MB) | 1 / 2 | `PermanentError: image too large: more than 10 MB` | 39 / 39 ms | no OCR | 2 / 3 MB |
| text on 5000x5000 = 25,000,000 pixels (**at** the limit), small as a file | 1 / 2 | success (71 characters) | 42 / 39 ms | 293 / 281 ms | 82 / 82 MB |
| text on 5001x5000 = 25,005,000 pixels (**over** the limit) | 1 / 2 | `PermanentError: image too large: 5001x5000 pixels, limit 25 million` | 40 / 40 ms | 1 / 1 ms (the header only) | 2 / 2 MB |

The memory after the engine is ready was 1,218 to 1,223 MB in every run: it is the committed memory of a JVM on a computer with a large default heap, so only the column "added" says something about the image.

### The sample's own images, for comparison (24 links, run twice, internet)

- The memory added by all 24 links in one run: **18 MB** (both runs); after the engine is ready, 1,222 MB.
- Working links (the same links in both runs): download 66 to 1,501 ms, OCR 53 to 444 ms (`ocraextended.png` 70 and 72 ms, `ansi-ocr.gif` 164 ms, `OCR-A-Comparison-2009.jpg` 438 to 444 ms, `OCRA.gif` 53 to 64 ms, `ocraextended-Character-Map.png` 354 to 362 ms). The download times differ by up to 2x for the same link (`OCR-A-Comparison-2009.jpg`, which is three lines of the input file: 1,501 / 813 / 829 ms in run 1 and 1,309 / 783 / 835 ms in run 2; the first request to a host is the slowest).
- The same outcomes as in `local-integration` and on EC2: `HTTP 404` (columbiamt.com, idautomation.com), `host not found` (files.microscan.com), and `Stream N cancelled` (barcodesoft.com; see `docs/experiments/barcodesoft-http2.md`).

### What the numbers say (no decision here; the student decides in task 8.4)

- Both limits work as 0013 says: one byte-limit refusal before the body is read (`Content-Length`), one pixel-limit refusal from the header, each costing no memory and about 40 ms.
- **The pixel limit is cheap, and the byte limit is not:** an image **at** 25 million pixels takes 0.3 s and 82 MB of native memory (the decoded image, about 3.4 bytes per pixel); a file just under 10 MB, with a lot of detail, takes **3.9 minutes** of OCR and **730 MB** on this computer, which has 24 CPUs. On a worker with 2 vCPUs (`micro`, `small`) it would be slower, and would pass the limit of 5 minutes per message (0021); and 730 MB is above `micro`'s 1 GB less the JVM and the second engine. A random-noise image is the worst case for OCR (it finds 38,548 "characters" in it), not a typical one; real images of 10 MB are more likely to be photographs, whose OCR cost depends on the amount of text-like detail, not on the file size. The two limits do not bound the cost of OCR: a file of 5 MB with the same detail would cost about the same.
- The sample's images are far from every limit (the largest memory added by all of them together is 18 MB).

## Part 2: on EC2 (tasks 8.2 and 8.3), in progress

Test: `local-app/src/test/java/dsp/ocr/localapp/WorkerMeasurementAwsTest.java`, run one instance at a time with `mvnw.cmd -Paws-tests verify -pl local-app -Dtest=WorkerMeasurementAwsTest -Dmeasure.type=<type> -Dmeasure.big=<true|false>`. One worker on one instance in standard credit mode, under `/usr/bin/time -v`, the real `worker.jar` of `dist/` (after the fix of task 9.2), with a worker queue and a results queue of the test's prefix and no manager. The queue holds 3 rounds of the sample's 24 links and, in every round, the image of 25 million pixels (5000x5000, 158,040 bytes); the run with `-Dmeasure.big=true` also holds the image just under 10 MB (the noise PNG of part 1), once. The two large images are uploaded to a private folder of the bucket (`measurement/<run>/`, deleted at the end); user-data downloads them with the instance profile and serves them on `127.0.0.1:8000` of the instance, so the links carry no credential (0013). The time per image is from the line per image of the worker's log, the memory from `time -v`. The student's plan: 2 runs on `t3.micro`, 2 on `t3.small`; the 10 MB image only in one run on `t3.small`.

### `t3.micro` (2 runs, 2026-11-15)

| | run 1 (`i-0def2d179560a608e`) | run 2 (`i-094be41658619b8eb`) |
|---|---|---|
| 75 tasks, launch to the last result | 193 s | 53 s |
| wall clock of the worker process (`time -v`) | 2:49.33 | 0:29.15 |
| mean download | 342 ms | 95 ms |
| mean OCR (39 images with OCR) | 6,017 ms | 617 ms |
| the image of 25 million pixels, three times: OCR | 10,801 / 9,603 / 10,485 ms | 951 / 1,017 / 967 ms |
| peak memory (`Maximum resident set size`) | 322,200 KB (315 MB) | 334,240 KB (326 MB) |

- Both runs: 75 of 75 results; the worker exited by itself after its queues were deleted (`Exit status: 1`, the stop of 0021), and the instance became `terminated` by itself.
- **The two runs differ by about 10 times in time, with the same JAR, the same images and the same queue, and the memory is the same.** The download is slower too in run 1 (3.6 times), so it is not only the OCR but the whole JVM. Not explained: it looks like CPU that was not available to the instance in run 1 (a `t3.micro` has a baseline of 10% of a vCPU in standard mode), but nothing in the logs shows credits, so this is a guess. The two runs are a range, not one number.
- The memory of a worker with 2 engines on the image of 25 million pixels is 315 to 326 MB, so it fits in a `micro` (1 GB), with no sign of memory pressure.

### `t3.small`, with the 10 MB image (run 3): failed

- Instance `i-0cbe76a6830cd57a2`, 2026-11-15, 76 tasks: 75 results came, and the 10 MB image (line 2000) never produced a result: the test stopped after 12 minutes with no result (939 s in all), and its `finally` terminated the instance. Nothing was left running (both regions checked).
- **No worker log of this run exists:** user-data uploads the log only when the process exits, and the instance was ended from outside. So it cannot be said from this run whether the image was still being processed, was returned to the queue by the limit of 5 minutes per message (0021) and received again, or whether the worker died. What is known: it did not end within 12 minutes of the other 75 results. A `failed after 3 attempts` result would need three attempts of up to 5 minutes each.
- What needs a change before another run is the test, not the product: it must upload the log while the worker runs (every 30 seconds), and delete `tasks/<task ID>/` (the texts of the measurement) at the end.

### `t3.small`, without the 10 MB image (run 4, 2026-11-15)

Instance `i-06343ca7d87c73d65`, the same 75 tasks as the `micro` runs, standard credit mode.

| | `t3.small` |
|---|---|
| 75 tasks, launch to the last result | 65 s |
| wall clock of the worker process (`time -v`) | 0:42.03 |
| mean download | 117 ms |
| mean OCR (39 images with OCR) | 1,450 ms |
| the image of 25 million pixels, three times: OCR | 1,106 / 6,492 / 1,697 ms |
| peak memory (`Maximum resident set size`) | 369,304 KB (361 MB) |

- 75 of 75 results; the worker exited by itself after its queues were deleted, and the instance became `terminated` by itself.
- The times of the same image differ inside one run too (the 25 million pixels: 1.1, 6.5 and 1.7 seconds on a `t3.small`; among the sample's images, some take 1 to 2 seconds in one round and 6 seconds in another). The student's rule, every time measurement at least twice, is not enough to give one number: the runs are a range.
- Not verified in this run: the live upload of the log every 30 seconds (the worker ended normally, so user-data's last upload wrote the same key). It is verified only when an instance is ended from outside.
- **The 10 MB image was not run again** (the student's decision): the one run (`t3.small`, run 3 above) is what is known about it.

### What the four runs say (no decision here; the student decides in task 8.4)

| | `t3.micro` run 1 | `t3.micro` run 2 | `t3.small` |
|---|---|---|---|
| mean OCR | 6,017 ms | 617 ms | 1,450 ms |
| 25 million pixels, OCR | about 10 s | about 1 s | 1.1 to 6.5 s |
| peak memory of the process | 315 MB | 326 MB | 361 MB |
| launch to the last result of 75 tasks | 193 s | 53 s | 65 s |

- **Memory:** 315 to 361 MB with 2 engines, 2 threads and the image of 25 million pixels, on both types: it fits a `t3.micro` (1 GB) with room. The memory does not choose the type. (The 10 MB image on the computer needed 730 MB more; it was not measured on EC2.)
- **Time:** the run-to-run range on one type (10 times on `micro`) is larger than the difference between the types, so the measurement does not separate `micro` from `small`. A `t3.small` has the same 2 vCPUs as a `t3.micro` with twice the baseline (20% against 10% per vCPU) and twice the memory.
- **Where the range may come from:** the credit mode (below); the logs do not show credits, so it is a hypothesis, not a finding. CloudWatch keeps `CPUCreditBalance` and `CPUCreditUsage` of an instance after it ends (5-minute resolution), which the student can read in the console for `i-0def2d179560a608e` (slow) and `i-094be41658619b8eb` (fast) to settle it.
- For the decision of the credit mode (standard against unlimited), see "The CPU credit mode" in `docs/open-questions.md`.

### Left in the bucket after these runs

- After runs 1 to 3 there were `tasks/<task ID>/texts/*.txt`, 39 objects in each of three task folders: the worker uploads the texts of the successful images there, and the test did not delete them. The student approved the deletion; the three folders were deleted (39 + 39 + 39 objects, 0 left under `tasks/`), and the test now deletes `tasks/<task ID>/` and `measurement/<run>/` at the end of every run. After run 4: nothing under `tasks/`, no queue of the measurement, 0 instances that are not `terminated` in both regions, and `mvnw.cmd -Paws-leftovers verify` passed.

## The decisions of task 8.4 (2026-11-15, by the student)

- **The credit mode:** unlimited for the workers, standard for the manager (0024, "The CPU credit mode"; `Launcher.launch(type, creditMode, tags, script)`; the specs and tests are updated). The reason: the workers do OCR for minutes and do not have time to accumulate credits, and the price is negligible by the estimate (a few tenths of a cent for a run on the sample file); the manager mostly waits for queues.
- **The hypothesis was not verified.** The factor of 9.75 between the two `t3.micro` runs is the factor of a limit to 10% of the CPU, but both instances were new and the second was fast. The CloudWatch metrics `CPUCreditBalance` and `CPUCreditUsage` of the two instances were not read, by the student's decision: unlimited removes the dependence on credits, so the decision is right whatever the cause is.
- **The worker's type is `t3.small`** (the manager's stays `t3.small`), for the memory in the worst case (730 MB for the image just under 10 MB) and not for the speed: the runs of one type differ by more than the two types do. `worker.instance.type=t3.small` in `config/app.properties` is set by the student.
- **Unchanged:** the visibility timeout of 60 seconds and the extension every 20 seconds (0007; ordinary OCR took 1 to 10 seconds), the 2 processing threads (0021; 315 to 361 MB), and the size limits (0013). The worst case of the limits is recorded in 0013 as a known limitation, for the README.
