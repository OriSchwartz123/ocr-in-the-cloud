## ADDED Requirements

### Requirement: One log line per image

The worker SHALL log one info line for every image it processes, whatever the outcome, with the task ID, the line number, the outcome (success, permanent error or transient error), and the time in milliseconds of the download and of the OCR (0024).

#### Scenario: A successful image
- **WHEN** a worker processes the image task of line 3 of a task, and its OCR succeeds
- **THEN** its log has one info line with the task ID, line 3, the outcome success, and the two times

#### Scenario: A permanent error
- **WHEN** a worker processes an image task whose link gives `HTTP 404`
- **THEN** its log has one info line for that image, with the outcome permanent error and the time of the download
