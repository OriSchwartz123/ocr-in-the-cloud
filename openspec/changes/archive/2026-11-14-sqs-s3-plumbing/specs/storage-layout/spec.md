# Spec Delta

## ADDED Requirements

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
