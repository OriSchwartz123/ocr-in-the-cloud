# 0014 — The worker's `ocr.tessdata` argument

- Status: accepted

## Context

Tesseract needs the folder that contains `eng.traineddata`, which is not inside the worker JAR (0010). The source of the file in the cloud, and its version, are open (`docs/open-questions.md`), and belong to the `ec2-deployment` change. The worker reads its settings from `key=value` command-line arguments (0011). There are six settings, shared by all components; the local application reads them from `config/app.properties` and passes them on to the manager, and the manager to its workers (0011). Loading the settings rejects unknown keys, and accepts only values with letters, digits and the characters `.`, `_`, `:`, `/` and `-`. The tests and local runs of the worker happen on Windows, where a path contains `\`.

## Decision

- The worker takes one more argument, `ocr.tessdata=<folder>`: the folder that contains `eng.traineddata`. Only the worker knows this key; it is not one of the six shared settings, and it is not in `config/app.properties`.
- The argument is required. The worker checks it at startup, before any other work: the folder exists and contains `eng.traineddata`.
- Its value may contain letters, digits and the characters `.`, `_`, `:`, `/`, `-` and `\`, so that a Windows path works when the worker is run locally.
- The value of this argument in the cloud is set in the `ec2-deployment` change, together with the source of the file.
- The tests that need `eng.traineddata` look for it, in this order: the folder `tessdata/` at the root of the repository (git-ignored), then the folder in the environment variable `TESSDATA_PREFIX`. If neither contains the file, these tests are skipped with a message that says where the file was looked for.

## Why

- An argument of the worker: the same way the worker gets every other setting (0011), and the same idea as `--tessdata` in the experiment.
- Not a shared setting: the local application passes its settings on to the manager and the workers (0011), and the folder on the student's computer is not the folder on EC2. A shared setting would carry the wrong path to the cloud.
- Required, and checked at startup: without the file the worker cannot process any image. Stopping at startup shows the problem once, in the log, instead of as an error on every image.
- `\` allowed: a Windows path such as `C:\dev\dsp-ass1\tessdata` must work for local runs. The six shared settings do not allow it because they go into the user-data script without quoting, and `\` is an escape character there. The cloud value is a Linux path, which does not need `\`.
- Tests: `tessdata/` at the root is where the file already is on the student's computer, so the tests really run there. `TESSDATA_PREFIX` is Tesseract's own convention, used in the experiment. Skipping instead of failing: a clean clone has no `eng.traineddata`, and the build without it must still succeed (`build-and-packaging`).

## Options considered and rejected

- A seventh shared setting in `config/app.properties`: the local application would pass its local path to the manager and the workers in the cloud.
- The environment variable `TESSDATA_PREFIX` as the worker's source: a second source of settings for one component, outside 0011.
- Only a parameter of the OCR class now, with the worker's source decided later: the worker could not be started with a working OCR engine in this change.
- Tests that fail when the file is missing: a clean build would fail.
- Maven downloading the file during the build: the build would depend on the internet and on another plugin.

## Consequences

- The `ec2-deployment` change must put `ocr.tessdata=<folder>` in the worker's user-data command, with a path without `\`.
- The manager does not know this argument, and does not pass it on; the worker's command line is built in `ec2-deployment`.
- On a computer without `eng.traineddata` in either place, the OCR tests are skipped, and only the download and classification tests run.
