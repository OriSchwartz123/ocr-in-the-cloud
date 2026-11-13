# local-application Specification

## Purpose
Defines the behavior of the local application (the client): its command-line arguments and their validation, and, as later changes add them, how it submits a task, waits for its done message and builds the HTML output.

## Requirements

### Requirement: Argument order

The local application SHALL accept the arguments `inputFileName outputFileName manager-clients-n worker-files-n [terminate]`, in this order: four required arguments, and an optional fifth.

#### Scenario: Four arguments
- **WHEN** the local application starts with `input.txt out.html 2 5` and `input.txt` exists
- **THEN** it accepts them: input file `input.txt`, output file `out.html`, manager-clients-n 2, worker-files-n 5, and no `terminate`

#### Scenario: Five arguments with terminate
- **WHEN** the local application starts with `input.txt out.html 2 5 terminate` and `input.txt` exists
- **THEN** it accepts them, with `terminate` given

### Requirement: Wrong number of arguments

The local application SHALL reject fewer than four or more than five arguments, print a usage line that shows the argument order, and exit with a non-zero status.

#### Scenario: Three arguments
- **WHEN** the local application starts with `input.txt out.html 2`
- **THEN** it prints the usage line and exits with a non-zero status

### Requirement: The fifth argument must be terminate

When a fifth argument is given, it SHALL be exactly `terminate`; any other value SHALL be rejected with an error that names it.

#### Scenario: A typo in terminate
- **WHEN** the local application starts with `input.txt out.html 2 5 terminat`
- **THEN** it exits with a non-zero status and an error that names `terminat`

### Requirement: The two n values are positive integers

manager-clients-n and worker-files-n SHALL be positive integers. A value that is not an integer, or is 0 or negative, SHALL be rejected with an error that names the argument.

#### Scenario: worker-files-n is zero
- **WHEN** the local application starts with `input.txt out.html 2 0`
- **THEN** it exits with a non-zero status and an error that names worker-files-n

#### Scenario: manager-clients-n is not a number
- **WHEN** the local application starts with `input.txt out.html two 5`
- **THEN** it exits with a non-zero status and an error that names manager-clients-n

### Requirement: The input file must exist

The input file SHALL be an existing, readable regular file. The output file is not checked, since it is written only at the end of the run.

#### Scenario: Input file does not exist
- **WHEN** the local application starts with `missing.txt out.html 2 5` and `missing.txt` does not exist
- **THEN** it exits with a non-zero status and an error that names `missing.txt`

### Requirement: Arguments are validated before settings and before AWS

The local application SHALL validate its arguments first, then load its settings (see `system-settings`), and only then do any other work. An error in either SHALL stop it before any call to AWS.

#### Scenario: Bad arguments and a missing settings file
- **WHEN** the local application starts with three arguments and `config/app.properties` does not exist
- **THEN** it reports the argument error, prints the usage line, and exits with a non-zero status, without a call to AWS
