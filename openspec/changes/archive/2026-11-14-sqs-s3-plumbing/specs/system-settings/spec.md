# Spec Delta

## ADDED Requirements

### Requirement: The region of every AWS client comes from the settings

Every AWS client of every component SHALL be created with the region of the setting `aws.region`, and with no other region (0009). No region SHALL be written in the code, and none SHALL be taken from the environment or from the AWS configuration file.

#### Scenario: A region in the environment
- **WHEN** `aws.region` is `us-east-1`, and the environment variable `AWS_REGION` is `us-west-2`
- **THEN** every call goes to `us-east-1`

### Requirement: One source of credentials per component

The AWS clients of the local application, and of the AWS tests, SHALL get their credentials only from the standard AWS credentials file. Those of the manager and the worker SHALL get them only from the one source chosen for them: the instance profile, `LabInstanceProfile`, by default, or the credentials file for a local run (0009). No other source SHALL be tried, including environment variables and Java system properties. No component SHALL print or log a key, a secret or a session token.

#### Scenario: Keys in environment variables
- **WHEN** the environment variables `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY` are set, and the credentials file has a valid profile
- **THEN** the calls of the local application are signed with the credentials of the file

#### Scenario: No credentials file
- **WHEN** a client of the local application makes its first call, and there is no credentials file
- **THEN** the call fails with an error that says the credentials could not be loaded from the file, and the instance profile is not tried

#### Scenario: The instance profile on a computer that is not an instance
- **WHEN** a client created with the instance profile as its source makes its first call, on a computer that has a credentials file but is not an EC2 instance
- **THEN** the call fails with an error that the credentials could not be loaded from the instance profile, and the file is not read

### Requirement: One retry strategy for every component

Every AWS client of every component SHALL be created with the SDK's retry strategy `standard`, set explicitly, with its default of three attempts in total (0020).

#### Scenario: A call that cannot connect
- **WHEN** a call is made to an endpoint that refuses every connection
- **THEN** the SDK makes exactly three attempts, and then throws

#### Scenario: Stated in the configuration
- **WHEN** an SQS client and an S3 client are created, for the local application and for the manager
- **THEN** the retry strategy in the configuration of each one is `standard`, with three attempts
