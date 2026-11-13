# 0010 — OCR library

- Status: accepted

## Context

The worker performs OCR on each image with a library. The OCR dependencies are only in the worker's `pom.xml` (0009). The library was chosen by an experiment on Windows and on Linux (EC2): `docs/experiments/ocr-comparison.md`.

## Decision

- Tesseract 5.5.3 through bytedeco javacpp-presets (`org.bytedeco:tesseract:5.5.3-1.5.14`).
- Native libraries for `windows-x86_64` and `linux-x86_64` only.

## Why

Based on the experiment (`docs/experiments/ocr-comparison.md`):

- Quality: the same as Tess4J, since it is the same OCR engine. On Windows, where both used Tesseract 5.5.3, the texts were identical. On Linux, Tess4J used Tesseract 5.5.0 from the Ubuntu repository, and the texts differed slightly, with neither consistently better.
- Speed: 5.4 times faster than Tess4J on Linux (about 235 ms against about 1,260 ms per image), and 2 times faster on Windows.
- Memory: less. On Linux, the process RSS was about 123 MB against about 164 MB.
- JAR size: 15.7 MB against 28.7 MB for Tess4J, even though it carries native libraries for two platforms.
- Nothing to install on the machine: the native libraries of Tesseract and Leptonica are inside the JAR.
- Only the two platforms we run on: the local computer (Windows x64) and EC2 (Linux x64). The artifact `tesseract-platform` would pull every platform.

## Options considered and rejected

- Tess4J 5.20.0: slower, needs Tesseract to be installed on Linux, a larger JAR, and creates the native engine on every call. Not checked: whether its low-level API allows creating the engine only once.
- javaOCR 1.0: needs training images for every character, and does not ship trained data.
- Asprise 15.3.0.3: the trial version is for evaluation only, for 30 days, and may not be run in a deployed system. The free version does not recognize OCR-A and OCR-B, which most of the sample file is made of. The license is expensive.
- Cloud services such as Textract: a cost per image, and the assignment describes a worker that performs OCR with a library. Not tested.

## Consequences

- On the first run on a machine, JavaCPP extracts the native libraries from the JAR to a cache folder: about 100 ms on Linux.
- The JAR does not include `eng.traineddata`, so the worker needs a source for this file. Open (`docs/open-questions.md`).
- The worker runs only on x86_64 instances (0009).
