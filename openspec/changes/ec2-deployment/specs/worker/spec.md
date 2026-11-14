## ADDED Requirements

### Requirement: One log line per image

The worker SHALL log one info line for every image it processes, whatever the outcome, with the time that the image took (0024).

#### Scenario: A successful image
- **WHEN** a worker processes an image task whose OCR succeeds
- **THEN** its log has one info line for that image, with the time it took

#### Scenario: A permanent error
- **WHEN** a worker processes an image task whose link gives `HTTP 404`
- **THEN** its log has one info line for that image, with the time it took
