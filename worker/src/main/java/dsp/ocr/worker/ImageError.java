package dsp.ocr.worker;

import java.util.Objects;

/**
 * Thrown by the download and the OCR engine for a condition they detect themselves. It holds the outcome that the
 * condition leads to, so nothing has to classify it again (design D1).
 */
public class ImageError extends Exception {
    private final transient ImageOutcome outcome;

    public ImageError(ImageOutcome outcome) {
        this(outcome, null);
    }

    public ImageError(ImageOutcome outcome, Throwable cause) {
        super(describe(outcome), cause);
        this.outcome = outcome;
    }

    private static String describe(ImageOutcome outcome) {
        Objects.requireNonNull(outcome, "outcome");
        if (outcome instanceof ImageOutcome.PermanentError p) {
            return p.description();
        }
        if (outcome instanceof ImageOutcome.TransientError t) {
            return t.reason();
        }
        throw new IllegalArgumentException("an ImageError cannot hold a success");
    }

    /** A {@link ImageOutcome.PermanentError} or a {@link ImageOutcome.TransientError}. */
    public ImageOutcome outcome() {
        return outcome;
    }

    static ImageError permanent(String description) {
        return new ImageError(new ImageOutcome.PermanentError(description));
    }
}
