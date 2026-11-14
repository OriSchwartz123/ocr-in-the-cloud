## ADDED Requirements

### Requirement: The settings in user-data are the launcher's own

A launched component SHALL get the six settings of the component that launched it, as `key=value` arguments in its user-data: a manager those of the client's settings file, and a worker those of its manager (0011). The values SHALL go into the script without quoting, which the character rule of the settings allows.

#### Scenario: The settings travel from the client to the worker
- **WHEN** a client with `s3.bucket=dsp-ocr-example` launches a manager, and the manager launches a worker
- **THEN** the user-data of both has `s3.bucket=dsp-ocr-example`

### Requirement: The cloud uses the instance profile by default

The user-data of a manager or of a worker SHALL NOT pass the `credentials` argument, so that the component uses its default source, the instance profile (0009).

#### Scenario: A manager on EC2
- **WHEN** a manager is started by its user-data
- **THEN** its log names the instance profile as its source of credentials
