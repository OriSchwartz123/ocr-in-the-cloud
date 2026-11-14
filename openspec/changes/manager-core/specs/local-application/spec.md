# Spec Delta

## ADDED Requirements

### Requirement: An input file with no links is rejected at startup

The local application SHALL reject at startup, with the checks of its arguments and before any call to AWS, an input file that has no line with a link, by the same rule as the manager (0023): a file with no bytes, or only lines that are empty or have only spaces and tabs. The error SHALL name the input file and exit with status 1.

#### Scenario: An empty input file
- **WHEN** the local application is run with an input file that has no bytes
- **THEN** it exits with status 1 and an error that names the input file and says it has no links, and makes no call to AWS

#### Scenario: Only blank lines
- **WHEN** the input file is `\r\n  \n\t\n`
- **THEN** it is rejected in the same way

#### Scenario: One link
- **WHEN** the input file has one line with a link and any number of blank lines
- **THEN** it is accepted

#### Scenario: A line that is not valid UTF-8
- **WHEN** the only line that is not blank has an invalid byte
- **THEN** it is accepted, since the manager gives it an error line

### Requirement: A done message with an error stops the client

When the client receives its done message with an error description and no summary file, it SHALL print the description, write no output file, delete the done message, its response queue and its task folder, send `terminate` if it was given (0020), and exit with status 1 (0020).

#### Scenario: The input file was not found
- **WHEN** the client receives a done message with the error `input file not found: b/tasks/x/input.txt`
- **THEN** it prints that error, writes no output file, deletes the message, its response queue and `tasks/x/`, and exits with status 1

#### Scenario: With terminate
- **WHEN** the same happens to a client run with `terminate`
- **THEN** it also sends the `terminate` message before it exits
