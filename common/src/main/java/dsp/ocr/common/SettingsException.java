package dsp.ocr.common;

/** The settings are missing, malformed or invalid. Unchecked, for the same reason as {@link MessageFormatException}. */
public class SettingsException extends RuntimeException {
    public SettingsException(String message) {
        super(message);
    }
}
