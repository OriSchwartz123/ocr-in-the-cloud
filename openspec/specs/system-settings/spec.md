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
- **WHEN** the manager starts with one valid `key=value` argument for every settings key, and valid `manager.clients.n` and `worker.files.n`
- **THEN** it loads the settings with those values

#### Scenario: Malformed argument
- **WHEN** the worker starts with an argument that contains no `=`
- **THEN** it exits with a non-zero status and a settings error that names the argument

#### Scenario: A key appears twice
- **WHEN** the manager starts with two arguments for `s3.bucket`
- **THEN** it exits with a non-zero status and a settings error that names `s3.bucket`

### Requirement: The arguments that only the manager or only the worker knows

In addition to the settings, the worker SHALL take the arguments `ocr.tessdata` (0014), `credentials` (0009), `queue.worker` and `queue.results` (0001), and `manager.instance` (0008), which only the worker knows, and the manager SHALL take the arguments `credentials` (0009), `manager.clients.n` and `worker.files.n` (0004), which only the manager knows; both take `environment` (0022). Every other argument of each SHALL be loaded as a setting, so an unknown key is still rejected.

#### Scenario: The worker's own argument
- **WHEN** the worker starts with one valid argument for every settings key, `ocr.tessdata=C:/dev/dsp-ass1/tessdata`, and valid `queue.worker` and `queue.results`
- **THEN** it loads the six settings, and takes the folder from `ocr.tessdata`

#### Scenario: The manager does not know the worker's argument
- **WHEN** the manager starts with one valid argument for every settings key, valid `manager.clients.n` and `worker.files.n`, and `ocr.tessdata=/opt/tessdata`
- **THEN** it exits with a non-zero status and a settings error that names `ocr.tessdata`

#### Scenario: The worker does not know the manager's argument
- **WHEN** the worker starts with valid arguments and `manager.clients.n=1`
- **THEN** it exits with a non-zero status and a settings error that names `manager.clients.n`

#### Scenario: The manager does not know manager.instance
- **WHEN** the manager starts with valid arguments and `manager.instance=i-0abc123`
- **THEN** it exits with a non-zero status and a settings error that names `manager.instance`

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

### Requirement: The worker's ocr.tessdata argument

`ocr.tessdata` SHALL be required by the worker, SHALL appear at most once, and is not one of the six shared settings or a key of `config/app.properties` (0014). Its value SHALL be non-empty and consist only of letters, digits and the characters `.`, `_`, `:`, `/`, `-` and `\`, so that a Windows path works for local runs.

#### Scenario: A Windows path
- **WHEN** the worker starts with `ocr.tessdata=C:\dev\dsp-ass1\tessdata`
- **THEN** the value is accepted, and the folder is `C:\dev\dsp-ass1\tessdata`

#### Scenario: A value with a space
- **WHEN** the worker starts with `ocr.tessdata=C:\My Files\tessdata`
- **THEN** it exits with a non-zero status and a settings error that names `ocr.tessdata`

#### Scenario: Given twice
- **WHEN** the worker starts with two `ocr.tessdata` arguments
- **THEN** it exits with a non-zero status and a settings error that names `ocr.tessdata`

#### Scenario: Not in the settings file
- **WHEN** the local application loads a settings file that contains `ocr.tessdata`
- **THEN** loading fails with a settings error that names `ocr.tessdata` as an unknown key

### Requirement: The region of every AWS client comes from the settings

Every AWS client of every component SHALL be created with the region of the setting `aws.region`, and with no other region (0009). No region SHALL be written in the code, and none SHALL be taken from the environment or from the AWS configuration file.

#### Scenario: A region in the environment
- **WHEN** `aws.region` is `us-east-1`, and the environment variable `AWS_REGION` is `us-west-2`
- **THEN** every call goes to `us-east-1`

### Requirement: One source of credentials per component

The AWS clients of the local application, and of the AWS tests, SHALL get their credentials only from the standard AWS credentials file. Those of the manager and the worker SHALL get them only from the one source chosen for them: the instance profile, `LabInstanceProfile`, by default, or the credentials file for a local run (0009). No other source SHALL be tried, including environment variables and Java system properties. No component SHALL print or log a key, a secret or a session token.

#### Scenario: Keys in environment variables
- **WHEN** the environment variables `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY` are set, and the credentials file has a valid profile
- **THEN** the calls of the local application are signed with the credentials of the file

#### Scenario: No credentials file
- **WHEN** a client of the local application makes its first call, and there is no credentials file
- **THEN** the call fails with an error that says the credentials could not be loaded from the file, and the instance profile is not tried

#### Scenario: The instance profile on a computer that is not an instance
- **WHEN** a client created with the instance profile as its source makes its first call, on a computer that has a credentials file but is not an EC2 instance
- **THEN** the call fails with an error that the credentials could not be loaded from the instance profile, and the file is not read

### Requirement: One retry strategy for every component

Every AWS client of every component SHALL be created with the SDK's retry strategy `standard`, set explicitly, with its default of three attempts in total (0020).

#### Scenario: A call that cannot connect
- **WHEN** a call is made to an endpoint that refuses every connection
- **THEN** the SDK makes exactly three attempts, and then throws

#### Scenario: Stated in the configuration
- **WHEN** an SQS client and an S3 client are created, for the local application and for the manager
- **THEN** the retry strategy in the configuration of each one is `standard`, with three attempts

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

### Requirement: The worker's manager.instance argument

On EC2 the worker SHALL require the argument `manager.instance=<instance ID>`, the instance ID of its manager, exactly once, with a value that follows the character rule of the shared settings (0008). With `environment=local` it SHALL NOT be required. It is not one of the six shared settings or a key of `config/app.properties`.

#### Scenario: Given on EC2
- **WHEN** the worker starts with valid arguments and `manager.instance=i-0abc123`
- **THEN** it watches the heartbeat of the instance `i-0abc123`

#### Scenario: Missing on EC2
- **WHEN** the worker starts with valid arguments, no `environment`, and no `manager.instance`
- **THEN** it exits with a non-zero status and a settings error that names `manager.instance`, before any call to AWS

#### Scenario: Not in the settings file
- **WHEN** the local application loads a settings file that contains `manager.instance`
- **THEN** loading fails with a settings error that names `manager.instance` as an unknown key

### Requirement: The environment argument of the manager and the worker

The manager and the worker SHALL each take the argument `environment=ec2` or `environment=local`, at most once; without it, the value SHALL be `ec2` (0022; 0008 for the worker). The user-data of a manager or a worker SHALL NOT pass it. Any other value, or a second argument, SHALL fail at startup with a settings error that names `environment`.

#### Scenario: Not given to the manager
- **WHEN** the manager starts with valid arguments and no `environment` argument
- **THEN** it runs as on EC2

#### Scenario: A local manager
- **WHEN** the manager starts with `environment=local`
- **THEN** it runs as on a local computer

#### Scenario: Not given to the worker
- **WHEN** the worker starts with valid arguments, `manager.instance`, and no `environment`
- **THEN** it runs as on EC2, with the watch of its manager's heartbeat

#### Scenario: A local worker
- **WHEN** the worker starts with `environment=local` and no `manager.instance`
- **THEN** it runs as on a local computer, with no watch

#### Scenario: Another value
- **WHEN** the manager or the worker starts with `environment=cloud`
- **THEN** it exits with a non-zero status and a settings error that names `environment` and the two allowed values
