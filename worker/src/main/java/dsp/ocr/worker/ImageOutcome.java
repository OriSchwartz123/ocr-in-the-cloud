package dsp.ocr.worker;

import java.util.Objects;

/**
 * The result of processing one image: exactly one of three cases (design D1, decisions 0007 and 0013).
 * A sealed type makes the compiler check that every caller handles all three.
 */
public sealed interface ImageOutcome {
    /** Longest allowed error description: it is the "short exception description" of the output line. */
    int MAX_DESCRIPTION_LENGTH = 200;

    /** The text found in the image. It may be empty: an image without text is a success (0013). */
    record Success(String text) implements ImageOutcome {
        public Success {
            Objects.requireNonNull(text, "text");
        }
    }

    /** The image can never be processed. Only this outcome becomes an error result, so only it has a description. */
    record PermanentError(String description) implements ImageOutcome {
        public PermanentError {
            Objects.requireNonNull(description, "description");
            if (description.length() > MAX_DESCRIPTION_LENGTH) {
                throw new IllegalArgumentException("error description longer than " + MAX_DESCRIPTION_LENGTH + " characters");
            }
            if (description.indexOf('\n') >= 0 || description.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("error description must be one line");
            }
        }
    }

    /** Processing may succeed later. The reason is only for the log; it is never sent (0007). */
    record TransientError(String reason) implements ImageOutcome {
        public TransientError {
            Objects.requireNonNull(reason, "reason");
        }
    }
}
