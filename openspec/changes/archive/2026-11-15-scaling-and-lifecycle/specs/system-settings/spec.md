# Spec Delta

## ADDED Requirements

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

## MODIFIED Requirements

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

## REMOVED Requirements

### Requirement: The manager's environment argument

**Reason**: The worker now takes the same argument (0008), so the rule that the worker does not know it no longer holds.
**Migration**: Replaced by "The environment argument of the manager and the worker", which keeps every rule for the manager.
