# Spec Delta

## MODIFIED Requirements

### Requirement: An invalid summary line is rejected

A summary line SHALL be rejected when it is not a single JSON object (including the JSON value `null`), has a field that is not listed, misses a required field, has a field of the wrong type, has both `textLocation` and `errorDescription`, or neither (0017).

#### Scenario: Both a location and a description
- **WHEN** a summary line that has both `textLocation` and `errorDescription`, or neither, is read
- **THEN** it is rejected as invalid

#### Scenario: An unknown field
- **WHEN** a summary line has the field `text`
- **THEN** it is rejected as invalid, with an error that names `text`

#### Scenario: A missing line number
- **WHEN** a summary line has no `lineNumber`
- **THEN** it is rejected as invalid, and the line number does not become 0

#### Scenario: A JSON value that is not an object
- **WHEN** a summary line is an array (`[]`), a number (`123`), a string (`"x"`) or `true`
- **THEN** it is rejected as invalid

#### Scenario: The JSON value null
- **WHEN** a summary line is the JSON value `null`
- **THEN** it is rejected as invalid, and no empty or missing summary line is returned
