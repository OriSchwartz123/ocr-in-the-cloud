package dsp.ocr.common;

/** The component's credentials source has no credentials (0009). The message names the source and the profile; it never has a key. */
public class MissingCredentialsException extends RuntimeException {
    public MissingCredentialsException(String message, Throwable cause) {
        super(message, cause);
    }
}
