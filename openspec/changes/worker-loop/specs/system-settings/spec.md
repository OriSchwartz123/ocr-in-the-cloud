## ADDED Requirements

### Requirement: The worker's credentials argument

The worker SHALL take the argument `credentials=instance` or `credentials=profile`, at most once (0009). `instance` SHALL make the instance profile its only source of credentials, and `profile` the credentials file. Without the argument the source SHALL be `instance`. Any other value, or a second argument, SHALL fail at startup with a settings error that names `credentials`.

#### Scenario: Not given
- **WHEN** the worker starts with valid arguments and no `credentials` argument
- **THEN** its AWS clients use only the instance profile

#### Scenario: A local run
- **WHEN** the worker starts with `credentials=profile`
- **THEN** its AWS clients use only the credentials file

#### Scenario: Another value
- **WHEN** the worker starts with `credentials=env`
- **THEN** it exits with a non-zero status and a settings error that names `credentials` and the two allowed values

### Requirement: The worker's queue URL arguments

The worker SHALL require the arguments `queue.worker=<URL>` and `queue.results=<URL>`: the queue URLs of its manager's worker queue and results queue (0001, 0011). Each SHALL appear exactly once, and its value SHALL follow the character rule of the shared settings, which allows `_`, because SQS allows it in a queue name. Neither is one of the six shared settings or a key of `config/app.properties`.

#### Scenario: Both given
- **WHEN** the worker starts with `queue.worker=https://sqs.us-east-1.amazonaws.com/123456789012/q-w` and `queue.results=https://sqs.us-east-1.amazonaws.com/123456789012/q-r`
- **THEN** it receives from the first URL and sends results to the second

#### Scenario: A queue name with `_`
- **WHEN** the worker starts with `queue.worker=https://sqs.us-east-1.amazonaws.com/123456789012/dsp-ocr-test_1-worker`
- **THEN** the value is accepted

#### Scenario: One is missing
- **WHEN** the worker starts without `queue.results`
- **THEN** it exits with a non-zero status and a settings error that names `queue.results`, before any call to AWS

#### Scenario: Not in the settings file
- **WHEN** the local application loads a settings file that contains `queue.worker`
- **THEN** loading fails with a settings error that names `queue.worker` as an unknown key

### Requirement: The worker checks its credentials at startup

After its arguments were checked and before its OCR engines are initialized, the worker SHALL ask its one source of credentials for credentials once (0009). If there are none, it SHALL print an error that names the source (and the profile, for the credentials file), make no call to SQS or S3, and exit with a non-zero status.

#### Scenario: A local run without the profile
- **WHEN** the worker starts with `credentials=profile`, and the credentials file has no profile `default`
- **THEN** it exits with a non-zero status and an error that names the credentials file and the profile `default`

#### Scenario: The instance profile on a computer that is not an instance
- **WHEN** the worker starts without `credentials` on a computer that is not an EC2 instance
- **THEN** it exits with a non-zero status and an error that names the instance profile

## MODIFIED Requirements

### Requirement: The manager and the worker read command-line arguments

The manager and the worker SHALL read their settings from their command-line arguments, one `key=value` argument per setting, with the same keys as the settings file (0011). They SHALL NOT read any settings file. In addition, the worker SHALL take the arguments `ocr.tessdata` (0014), `credentials` (0009), `queue.worker` and `queue.results` (0001), which only the worker knows; every other argument of the worker SHALL be loaded as a setting, so an unknown key is still rejected.

#### Scenario: Settings from arguments
- **WHEN** the manager starts with one valid `key=value` argument for every settings key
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
- **WHEN** the manager starts with one valid argument for every settings key and `ocr.tessdata=/opt/tessdata`
- **THEN** it exits with a non-zero status and a settings error that names `ocr.tessdata`
