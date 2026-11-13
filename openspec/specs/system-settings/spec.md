# system-settings Specification

## Purpose
Defines the non-secret settings of the system, where each component reads them from — a file for the local application, command-line arguments for the manager and the worker — and how they are validated before any component starts working.

## Requirements

### Requirement: The settings keys

The system SHALL have exactly these settings, all required:
- `aws.region`: the one region of the system (0009).
- `s3.bucket`: the name of the system's bucket (0006).
- `ami.id`: the ID of the machine image for the manager and the workers (0009).
- `manager.instance.type`: the instance type of a manager.
- `worker.instance.type`: the instance type of a worker.
- `instances.global.cap`: the global instance cap (0003).

#### Scenario: All keys present and valid
- **WHEN** the settings are loaded from a source that contains every key with a valid value
- **THEN** loading succeeds and each setting has the value from the source

#### Scenario: A key is missing
- **WHEN** the settings are loaded from a source without `ami.id`
- **THEN** loading fails with a settings error that names `ami.id`

### Requirement: Unknown keys are rejected

Loading SHALL fail with a settings error that names the key when the source contains a key that is not one of the settings keys. This catches typos, and ensures that no credential can be passed as a setting.

#### Scenario: A credential key
- **WHEN** the settings are loaded from a source that also contains `aws_secret_access_key`
- **THEN** loading fails with a settings error that names that key, and the error does not include its value

### Requirement: The local application reads a settings file

The local application SHALL read its settings from `config/app.properties`, relative to its working directory. The repository SHALL contain only `config/app.properties.example`, with every key and no real values; `config/app.properties` SHALL stay git-ignored.

#### Scenario: Settings file is missing
- **WHEN** the local application starts and `config/app.properties` does not exist
- **THEN** it exits with a non-zero status and a message that says to copy `config/app.properties.example` to `config/app.properties` and fill it in

### Requirement: The manager and the worker read command-line arguments

The manager and the worker SHALL read their settings from their command-line arguments, one `key=value` argument per setting, with the same keys as the settings file (0011). They SHALL NOT read any settings file.

#### Scenario: Settings from arguments
- **WHEN** the manager starts with one valid `key=value` argument for every settings key
- **THEN** it loads the settings with those values

#### Scenario: Malformed argument
- **WHEN** the worker starts with an argument that contains no `=`
- **THEN** it exits with a non-zero status and a settings error that names the argument

#### Scenario: A key appears twice
- **WHEN** the manager starts with two arguments for `s3.bucket`
- **THEN** it exits with a non-zero status and a settings error that names `s3.bucket`

### Requirement: Settings can be turned into command-line arguments

The loaded settings SHALL be convertible to the list of `key=value` arguments that, when given to the manager or the worker, load the same settings. This is how the local application passes its settings to the manager, and the manager to its workers (0011).

#### Scenario: Round trip from file to arguments
- **WHEN** settings loaded from a settings file are converted to arguments, and those arguments are loaded again
- **THEN** the second settings are equal to the first

### Requirement: Values are safe for a command line

Every value SHALL be non-empty and consist only of letters, digits and the characters `.`, `_`, `:`, `/` and `-`. A value with any other character, such as a space, a quote or `;`, SHALL be rejected, so that the arguments can be placed in the user-data script without quoting.

#### Scenario: Value with a space
- **WHEN** the settings are loaded with `s3.bucket` equal to `my bucket`
- **THEN** loading fails with a settings error that names `s3.bucket`

### Requirement: The region is one that the environment allows

`aws.region` SHALL be `us-east-1` or `us-west-2`, the only regions of the AWS Academy environment.

#### Scenario: Another region
- **WHEN** the settings are loaded with `aws.region` equal to `eu-west-1`
- **THEN** loading fails with a settings error that names `aws.region` and the allowed values

### Requirement: The global instance cap never exceeds 19

`instances.global.cap` SHALL be an integer from 4 to 19. 19 is the assignment's maximum, and 20 or more instances deactivate the account; 4 is the minimum for which the per-manager worker cap is at least 1.

#### Scenario: Cap above 19
- **WHEN** the settings are loaded with `instances.global.cap` equal to 20
- **THEN** loading fails with a settings error that names `instances.global.cap` and the allowed range

#### Scenario: Cap that is not a number
- **WHEN** the settings are loaded with `instances.global.cap` equal to `nine`
- **THEN** loading fails with a settings error that names `instances.global.cap`

### Requirement: The per-manager worker cap is derived from the global instance cap

The settings SHALL provide the per-manager worker cap as the global instance cap minus 3 (0003). It SHALL NOT be a setting of its own.

#### Scenario: Cap of 9
- **WHEN** the settings are loaded with `instances.global.cap` equal to 9
- **THEN** the per-manager worker cap is 6

### Requirement: Invalid settings stop a component before any work

Every component SHALL load and validate its settings at startup, before any other work and before any call to AWS. On a settings error it SHALL print the error and exit with a non-zero status.

#### Scenario: Invalid cap at the local application
- **WHEN** the local application starts with `instances.global.cap` equal to 25 in its settings file
- **THEN** it exits with a non-zero status, and makes no call to AWS
