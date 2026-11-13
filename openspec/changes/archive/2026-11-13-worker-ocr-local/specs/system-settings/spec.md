# Spec Delta

## MODIFIED Requirements

### Requirement: The manager and the worker read command-line arguments

The manager and the worker SHALL read their settings from their command-line arguments, one `key=value` argument per setting, with the same keys as the settings file (0011). They SHALL NOT read any settings file. In addition, the worker SHALL take the argument `ocr.tessdata`, which only the worker knows (0014); every other argument of the worker SHALL be loaded as a setting, so an unknown key is still rejected.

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
- **WHEN** the worker starts with one valid argument for every settings key and `ocr.tessdata=C:/dev/dsp-ass1/tessdata`
- **THEN** it loads the six settings, and takes the folder from `ocr.tessdata`

#### Scenario: The manager does not know the worker's argument
- **WHEN** the manager starts with one valid argument for every settings key and `ocr.tessdata=/opt/tessdata`
- **THEN** it exits with a non-zero status and a settings error that names `ocr.tessdata`

## ADDED Requirements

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
