## ADDED Requirements

### Requirement: The key and the encoding of a text object

The worker SHALL upload the text of a line to `tasks/<task ID>/texts/<line number>.txt` in the bucket of `s3.bucket`, with the line number in decimal and no leading zeros (0006). The body SHALL be the text as UTF-8 bytes, with the content type `text/plain; charset=utf-8`. A second upload for the same line SHALL replace the first.

#### Scenario: Line 7 of a task
- **WHEN** the worker uploads the text of line 7 of the task `123e4567-e89b-12d3-a456-426614174000`
- **THEN** the object is `tasks/123e4567-e89b-12d3-a456-426614174000/texts/7.txt`

#### Scenario: A text in Hebrew
- **WHEN** the extracted text is `שלום €`
- **THEN** the object holds exactly its UTF-8 bytes, and the client reads it back unchanged

#### Scenario: The same line twice
- **WHEN** two results for line 7 of the same task are uploaded, one after the other
- **THEN** there is one object for line 7, with the second text
