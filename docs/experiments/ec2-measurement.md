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

## Part 2: on EC2 (tasks 8.2 and 8.3)

Not done. Planned: the real worker JAR on `t3.micro` and then `t3.small`, one instance at a time, under `/usr/bin/time -v`, in standard credit mode, with a worker queue and a results queue with the test's prefix filled with the image tasks of the sample's links (several rounds); the time per image from the line per image in the log, and the peak memory from `time -v`. Each measurement is run at least twice.
