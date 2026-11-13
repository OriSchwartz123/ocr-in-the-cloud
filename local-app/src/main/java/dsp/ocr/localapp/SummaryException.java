package dsp.ocr.localapp;

/** The summary file cannot be used. The message is {@code summary file line <n>: <reason>} (design D4). */
public class SummaryException extends RuntimeException {
    public SummaryException(String message) {
        super(message);
    }

    public SummaryException(String message, Throwable cause) {
        super(message, cause);
    }
}
