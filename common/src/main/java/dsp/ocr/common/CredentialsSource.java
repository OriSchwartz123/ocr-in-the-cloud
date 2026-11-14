package dsp.ocr.common;

/**
 * Where a component gets its AWS credentials. Exactly one source per component, never a chain (decision 0009).
 */
public enum CredentialsSource {
    /** The standard credentials file, profile "default" unless AWS_PROFILE names another one. */
    CREDENTIALS_FILE,
    /** The LabInstanceProfile of the EC2 instance. */
    INSTANCE_PROFILE;

    /** The key of the startup argument that chooses the source, for the manager and the worker (0009). */
    public static final String ARGUMENT_KEY = "credentials";

    /**
     * The source named by the value of the {@code credentials} argument: {@code instance} (also when the argument is
     * absent, so the value is null) or {@code profile}. Any other value is a settings error. The value is not printed:
     * a key pasted by mistake must never reach a log (0009).
     */
    public static CredentialsSource fromArgument(String value) {
        if (value == null || value.equals("instance")) {
            return INSTANCE_PROFILE;
        }
        if (value.equals("profile")) {
            return CREDENTIALS_FILE;
        }
        throw new SettingsException("setting '" + ARGUMENT_KEY + "' must be 'instance' or 'profile'");
    }
}
