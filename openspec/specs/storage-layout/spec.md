# storage-layout Specification

## Purpose
Defines what the system stores in S3 and in what form: in this change, the format of the summary file that the manager writes and the client reads; later changes add the bucket, the task folders and the `jars` folder.

## Requirements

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

### Requirement: The fields of a summary line

Each summary line SHALL have the fields `lineNumber` (at least 1), `link` (non-empty) and `success`, and either `textLocation` (`{bucket, key}`) when `success` is true, or a non-empty `errorDescription` when it is false; the field that does not apply SHALL NOT be written (0017). A summary line SHALL have no `type` and no `taskId`.

#### Scenario: A successful image
- **WHEN** the summary line of line 1, link `http://example.com/a.png`, whose text was uploaded to the key `tasks/<task ID>/texts/1` in bucket `b`, is written
- **THEN** it is `{"lineNumber":1,"link":"http://example.com/a.png","success":true,"textLocation":{"bucket":"b","key":"tasks/<task ID>/texts/1"}}`, with no `errorDescription`

#### Scenario: A failed image
- **WHEN** the summary line of line 2, link `http://example.com/missing.png`, which ended in the error description `HTTP 404`, is written
- **THEN** it is `{"lineNumber":2,"link":"http://example.com/missing.png","success":false,"errorDescription":"HTTP 404"}`, with no `textLocation`

### Requirement: A summary line never holds the text

No summary line SHALL contain an extracted text; a successful line SHALL give only the S3 location of its text (0006).

#### Scenario: A long text
- **WHEN** the summary line of an image whose extracted text is several kilobytes long is written
- **THEN** its size does not depend on the text: it has the location of the text and not the text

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

### Requirement: Creating the bucket if it does not exist

The system SHALL use one bucket, named by the setting `s3.bucket`, in the region of the setting `aws.region` (0006). Creating the bucket SHALL create it when it does not exist, and SHALL succeed with no change when the account already owns it. A name that belongs to another account SHALL fail with an error that names the bucket and the setting `s3.bucket`.

#### Scenario: The bucket does not exist yet
- **WHEN** the bucket is created, and there is no bucket with that name
- **THEN** the bucket exists afterwards, in the region of `aws.region`

#### Scenario: The bucket exists
- **WHEN** the bucket is created, and the account already owns it
- **THEN** there is no error, and the objects already in the bucket are unchanged

#### Scenario: Created in us-east-1
- **WHEN** `aws.region` is `us-east-1`, and the bucket does not exist
- **THEN** the bucket is created in `us-east-1`, with no error about its location

#### Scenario: A name of another account
- **WHEN** the name belongs to a bucket of another account
- **THEN** creating it fails with an error that names the bucket and `s3.bucket`

### Requirement: Deleting a task folder

Deleting the folder of a task SHALL delete every object whose key starts with `tasks/<task ID>/`, whatever their number (0006), and SHALL NOT delete any object outside that prefix. A prefix that does not end with `/` SHALL be rejected, so that one task folder can never match another.

#### Scenario: A folder with many objects
- **WHEN** the folder of a task holds 1,500 objects, and is deleted
- **THEN** no object with the prefix `tasks/<task ID>/` is left, and the objects of other tasks are unchanged

#### Scenario: A key that only starts like the folder
- **WHEN** another object has a key that starts with `tasks/<task ID>` and continues with a character other than `/`
- **THEN** that object is not deleted

#### Scenario: A prefix without the final slash
- **WHEN** a folder is deleted with the prefix `tasks/<task ID>`
- **THEN** the call fails before anything is deleted

### Requirement: The key of the input file

The local application SHALL upload its input file, unchanged, to the key `tasks/<task ID>/input.txt` in the bucket of `s3.bucket`, whatever the file is named on the computer (0006). No part of the local file name SHALL appear in the key.

#### Scenario: An input file with another name
- **WHEN** the local application is run with the input file `C:\data\my images.txt`
- **THEN** the object `tasks/<task ID>/input.txt` holds exactly the bytes of that file, and no key of the task contains `my images`

#### Scenario: The same key in the new task message
- **WHEN** the local application sends its new task message
- **THEN** the S3 location of the input file in the message is the bucket of `s3.bucket` and the key `tasks/<task ID>/input.txt`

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

### Requirement: The JARs are in the jars folder

The manager JAR and the worker JAR SHALL be the objects `jars/manager.jar` and `jars/worker.jar` in the bucket of the settings, and every startup of an instance SHALL download its component's JAR from there (0006, 0009, 0024).

#### Scenario: A worker instance starts up
- **WHEN** a worker instance starts up
- **THEN** it runs the object `jars/worker.jar` of the bucket of the settings as it is at that moment

#### Scenario: A new version of a JAR
- **WHEN** a new worker JAR was uploaded to `jars/worker.jar`, and a worker is launched after that
- **THEN** the new worker runs the new JAR, with no new machine image

### Requirement: The logs of the instances

The log of every instance's process SHALL be the object `logs/<role>-<instance ID>.log` in the bucket of the settings, where the role is `manager` or `worker` (0024).

#### Scenario: A worker's log
- **WHEN** the process of the worker on the instance `i-0abc` exits, and the upload succeeds
- **THEN** the bucket has the object `logs/worker-i-0abc.log` with the output of that process
