# Spec Delta

## ADDED Requirements

### Requirement: The key of the input file

The local application SHALL upload its input file, unchanged, to the key `tasks/<task ID>/input.txt` in the bucket of `s3.bucket`, whatever the file is named on the computer (0006). No part of the local file name SHALL appear in the key.

#### Scenario: An input file with another name
- **WHEN** the local application is run with the input file `C:\data\my images.txt`
- **THEN** the object `tasks/<task ID>/input.txt` holds exactly the bytes of that file, and no key of the task contains `my images`

#### Scenario: The same key in the new task message
- **WHEN** the local application sends its new task message
- **THEN** the S3 location of the input file in the message is the bucket of `s3.bucket` and the key `tasks/<task ID>/input.txt`
