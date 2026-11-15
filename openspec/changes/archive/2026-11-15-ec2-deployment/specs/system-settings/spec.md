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

### Requirement: The manager's environment argument

The manager SHALL take the argument `environment=ec2` or `environment=local`, at most once; without it, the value SHALL be `ec2` (0022). The user-data of a manager SHALL NOT pass it. Any other value, or a second argument, SHALL fail at startup with a settings error that names `environment`. The worker SHALL NOT know it.

#### Scenario: Not given
- **WHEN** the manager starts with valid arguments and no `environment` argument
- **THEN** it runs as on EC2

#### Scenario: A local run
- **WHEN** the manager starts with `environment=local`
- **THEN** it runs as on a local computer

#### Scenario: Another value
- **WHEN** the manager starts with `environment=cloud`
- **THEN** it exits with a non-zero status and a settings error that names `environment` and the two allowed values

#### Scenario: The worker does not know it
- **WHEN** the worker starts with valid arguments and `environment=local`
- **THEN** it exits with a non-zero status and a settings error that names `environment`

## MODIFIED Requirements

### Requirement: The arguments that only the manager or only the worker knows

In addition to the settings, the worker SHALL take the arguments `ocr.tessdata` (0014), `credentials` (0009), `queue.worker` and `queue.results` (0001), which only the worker knows, and the manager SHALL take the arguments `credentials` (0009), `manager.clients.n` and `worker.files.n` (0004), and `environment` (0022), which only the manager knows. Every other argument of each SHALL be loaded as a setting, so an unknown key is still rejected.

#### Scenario: The worker's own argument
- **WHEN** the worker starts with one valid argument for every settings key, `ocr.tessdata=C:/dev/dsp-ass1/tessdata`, and valid `queue.worker` and `queue.results`
- **THEN** it loads the six settings, and takes the folder from `ocr.tessdata`

#### Scenario: The manager does not know the worker's argument
- **WHEN** the manager starts with one valid argument for every settings key, valid `manager.clients.n` and `worker.files.n`, and `ocr.tessdata=/opt/tessdata`
- **THEN** it exits with a non-zero status and a settings error that names `ocr.tessdata`

#### Scenario: The worker does not know the manager's argument
- **WHEN** the worker starts with valid arguments and `manager.clients.n=1`
- **THEN** it exits with a non-zero status and a settings error that names `manager.clients.n`
