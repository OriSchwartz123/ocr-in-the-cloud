# Experiment: AWS Academy environment test

- Status: complete
- Date: 2026-11-13
- Code: none (manual checks in the AWS console and on the instances)
- Closed: "Can a machine image be created?" and "Does user-data run only on the first launch of an instance?" (Verify in the lab or in the documentation)

## Goal

Check in the AWS Academy lab the assumptions that the deployment depends on (0008, 0009), before writing the deployment code: instance permissions, creating a machine image, the behaviour of user-data, and the instance settings that the console offers.

## What was checked and what was found

### `LabInstanceProfile`

- Checked: an instance launched with `LabInstanceProfile` ran `aws sts get-caller-identity`, and downloaded files from S3.
- Found: the instance was identified as `assumed-role/LabRole`, and downloaded files from S3 without any key on the instance.
- Meaning: the permissions in the cloud work as planned in 0009, with no credentials on the instance.

### Machine image

- Checked: creating a machine image from an instance, and launching a new instance from it.
- Found: creating a machine image is allowed. The machine image `ocr-base-v1` (`ami-010444016b6bf3b31`) was created from an instance with Java 17 and Tesseract 5.5.0 installed. A new instance launched from it came up with both installed.
- Meaning: 0009 uses our own machine image. Tesseract from the repository is not needed with bytedeco (0010), so it is in `ocr-base-v1` only because of the OCR experiment.

### The start of the user-data script

- Checked: user-data with spaces before `#!/bin/bash`, and user-data with `#!/bin/bash` at the very start of the file.
- Found: with spaces before `#!/bin/bash`, the script did not run. `cloud-init status` returned `error`, with no other visible error. With `#!/bin/bash` at the start of the file: `status: done`.
- Meaning: the user-data that the code builds must start exactly with `#!/bin/bash` (0009). The failure is silent, so it is easy to miss.

### user-data on a restart

- Checked: the user-data script writes a line to a log file. The instance was rebooted, and `uptime -s` confirmed that it had started again.
- Found: after the reboot, no line was added to the log file. user-data runs only on the first launch of an instance.
- Meaning: an instance that the environment restarts in the next session comes up without its software running. This supports terminating instead of stopping, and the cleanup script (0008).

### CPU credit mode

- Found: `Credit specification: standard` can be set when launching a `t3` instance.
- Meaning: the choice of credit mode is possible. The decision is still open, together with the worker's instance type (`docs/open-questions.md`).

### Instance metadata

- Found: instances come with `IMDSv2: Required`. The option "Allow tags in instance metadata" is off by default. When it is on, an instance can read its own tags without a call to EC2.
- Meaning: an option for the manager to read its own "marked for shutdown" tag without a call to EC2. Not decided (`docs/open-questions.md`).

### EC2 Instance Connect

- Found: EC2 Instance Connect from the browser needs SSH to be open from AWS's addresses, not from the user's address. So in the experiment, SSH was opened from `0.0.0.0/0`.
- Meaning: this was for manual checks only. When the project launches instances, there is no need for such access.

### S3 bucket namespace

- Found: the screen for creating a bucket in S3 has a new option, `Account Regional namespace`. In the experiment, `Global namespace` was chosen.
- Not checked: how the new option affects bucket names and access from the code (`docs/open-questions.md`).

### Price

- The price of `t3.small` shown in the console: $0.0208 per hour.

## The OCR experiment in the same environment

The Linux run of the OCR comparison was made in this environment: `t3.small`, Ubuntu 26.04.1 LTS, `standard` credit mode. Results: `docs/experiments/ocr-comparison.md`.
