# Spec Delta

## ADDED Requirements

### Requirement: The manager's credentials argument

The manager SHALL take the argument `credentials=instance` or `credentials=profile`, at most once (0009). `instance` SHALL make the instance profile its only source of credentials, and `profile` the credentials file. Without the argument the source SHALL be `instance`. Any other value, or a second argument, SHALL fail at startup with a settings error that names `credentials`.

#### Scenario: Not given
- **WHEN** the manager starts with valid arguments and no `credentials` argument
- **THEN** its AWS clients use only the instance profile

#### Scenario: A local run
- **WHEN** the manager starts with `credentials=profile`
- **THEN** its AWS clients use only the credentials file

#### Scenario: Another value
- **WHEN** the manager starts with `credentials=env`
- **THEN** it exits with a non-zero status and a settings error that names `credentials` and the two allowed values, without printing the value

### Requirement: The manager's n arguments

The manager SHALL require the arguments `manager.clients.n=<n>` and `worker.files.n=<n>`, each exactly once, each a positive integer: the values of the client that launched it (0004). Neither is one of the six shared settings or a key of `config/app.properties`.

#### Scenario: Both given
- **WHEN** the manager starts with `manager.clients.n=2` and `worker.files.n=5`
- **THEN** it has at most two active tasks, and keeps 5 as its worker-files-n

#### Scenario: One is missing
- **WHEN** the manager starts without `manager.clients.n`
- **THEN** it exits with a non-zero status and a settings error that names `manager.clients.n`, before any call to AWS

#### Scenario: Not a positive integer
- **WHEN** the manager starts with `worker.files.n=0` or `worker.files.n=x`
- **THEN** it exits with a non-zero status and a settings error that names `worker.files.n`

#### Scenario: Not in the settings file
- **WHEN** the local application loads a settings file that contains `manager.clients.n`
- **THEN** loading fails with a settings error that names `manager.clients.n` as an unknown key

### Requirement: The manager checks its credentials at startup

After its arguments were checked and before its first call to AWS, the manager SHALL ask its one source of credentials for credentials once (0009). If there are none, it SHALL print an error that names the source (and the profile, for the credentials file), make no call to AWS, and exit with a non-zero status.

#### Scenario: A local run without the profile
- **WHEN** the manager starts with `credentials=profile`, and the credentials file has no profile `default`
- **THEN** it exits with a non-zero status and an error that names the credentials file and the profile `default`, and no queue is created

## MODIFIED Requirements

### Requirement: The manager and the worker read command-line arguments

The manager and the worker SHALL read their settings from their command-line arguments, one `key=value` argument per setting, with the same keys as the settings file (0011). They SHALL NOT read any settings file. In addition, the worker SHALL take the arguments `ocr.tessdata` (0014), `credentials` (0009), `queue.worker` and `queue.results` (0001), which only the worker knows, and the manager SHALL take the arguments `credentials` (0009), `manager.clients.n` and `worker.files.n` (0004), which only the manager knows; every other argument of each SHALL be loaded as a setting, so an unknown key is still rejected.

#### Scenario: Settings from arguments
- **WHEN** the manager starts with one valid `key=value` argument for every settings key, and valid `manager.clients.n` and `worker.files.n`
- **THEN** it loads the settings with those values

#### Scenario: Malformed argument
- **WHEN** the worker starts with an argument that contains no `=`
- **THEN** it exits with a non-zero status and a settings error that names the argument

#### Scenario: A key appears twice
- **WHEN** the manager starts with two arguments for `s3.bucket`
- **THEN** it exits with a non-zero status and a settings error that names `s3.bucket`

#### Scenario: The worker's own argument
- **WHEN** the worker starts with one valid argument for every settings key, `ocr.tessdata=C:/dev/dsp-ass1/tessdata`, and valid `queue.worker` and `queue.results`
- **THEN** it loads the six settings, and takes the folder from `ocr.tessdata`

#### Scenario: The manager does not know the worker's argument
- **WHEN** the manager starts with one valid argument for every settings key, valid `manager.clients.n` and `worker.files.n`, and `ocr.tessdata=/opt/tessdata`
- **THEN** it exits with a non-zero status and a settings error that names `ocr.tessdata`

#### Scenario: The worker does not know the manager's argument
- **WHEN** the worker starts with valid arguments and `manager.clients.n=1`
- **THEN** it exits with a non-zero status and a settings error that names `manager.clients.n`
