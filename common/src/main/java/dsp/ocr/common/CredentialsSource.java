package dsp.ocr.common;

/**
 * Where a component gets its AWS credentials. Exactly one source per component, never a chain (decision 0009).
 */
public enum CredentialsSource {
    /** The standard credentials file, profile "default" unless AWS_PROFILE names another one. */
    CREDENTIALS_FILE,
    /** The LabInstanceProfile of the EC2 instance. */
    INSTANCE_PROFILE
}
