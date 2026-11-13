package dsp.ocr.common;

/**
 * A message could not be created or decoded: invalid JSON, wrong type, missing or unknown field, or a value out of range.
 * Unchecked, because a record's canonical constructor cannot declare a checked exception (design D5).
 */
public class MessageFormatException extends RuntimeException {
    public MessageFormatException(String message) {
        super(message);
    }

    public MessageFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
