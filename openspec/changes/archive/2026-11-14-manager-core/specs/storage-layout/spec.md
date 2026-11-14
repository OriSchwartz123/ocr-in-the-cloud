# Spec Delta

## ADDED Requirements

### Requirement: The key and the encoding of the summary file

The manager SHALL write the summary file of a task to `tasks/<task ID>/summary.jsonl` in the bucket of `s3.bucket`, as UTF-8 bytes with the content type `text/plain; charset=utf-8`, each line ending with a line break (0006). A task with no lines SHALL have an empty summary file. The done message SHALL give this location.

#### Scenario: The summary file of a task
- **WHEN** the manager finishes the task `123e4567-e89b-12d3-a456-426614174000`
- **THEN** the summary file is `tasks/123e4567-e89b-12d3-a456-426614174000/summary.jsonl`, and the done message names that bucket and key

#### Scenario: Read by the client
- **WHEN** the client reads a summary file that the manager wrote, with a link in Hebrew
- **THEN** every line decodes as a summary line, with the link unchanged

#### Scenario: No lines
- **WHEN** the task has no line with a link
- **THEN** the summary file exists and has no bytes

## MODIFIED Requirements

### Requirement: The summary file has one JSON line per image

The summary file of a task SHALL contain exactly one line per line of the input file that is not blank, each line a single JSON object, sorted by line number, with no line number repeated (0005, 0006, 0023). A link that appears twice in the input file SHALL have two lines.

#### Scenario: A task of three images
- **WHEN** the summary file of a task with three image tasks, for the line numbers 1, 2 and 3, is read
- **THEN** it has three lines, with the line numbers 1, 2 and 3 in this order, and each line is one JSON object

#### Scenario: A link that appears twice
- **WHEN** the input file has the same link on lines 1 and 2
- **THEN** the summary file has a line for line number 1 and a separate line for line number 2, each with that link

#### Scenario: A blank line
- **WHEN** the input file has links on lines 1 and 3, and line 2 is blank
- **THEN** the summary file has two lines, with the line numbers 1 and 3

#### Scenario: A line that is not valid UTF-8
- **WHEN** line 2 of the input file has an invalid byte
- **THEN** the summary file has a line for line number 2, with an error, between the lines of 1 and 3
