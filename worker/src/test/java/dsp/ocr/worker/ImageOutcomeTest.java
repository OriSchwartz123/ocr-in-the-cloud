package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ImageOutcomeTest {
    @Test
    void recordsRejectNull() {
        assertThrows(NullPointerException.class, () -> new ImageOutcome.Success(null));
        assertThrows(NullPointerException.class, () -> new ImageOutcome.PermanentError(null));
        assertThrows(NullPointerException.class, () -> new ImageOutcome.TransientError(null));
    }

    @Test
    void permanentErrorRejectsLongDescription() {
        assertDoesNotThrow(() -> new ImageOutcome.PermanentError("x".repeat(200)));
        assertThrows(IllegalArgumentException.class, () -> new ImageOutcome.PermanentError("x".repeat(201)));
    }

    @Test
    void permanentErrorRejectsLineBreak() {
        assertThrows(IllegalArgumentException.class, () -> new ImageOutcome.PermanentError("a\nb"));
        assertThrows(IllegalArgumentException.class, () -> new ImageOutcome.PermanentError("a\rb"));
    }

    @Test
    void emptyTextIsASuccess() {
        assertDoesNotThrow(() -> new ImageOutcome.Success(""));
    }

    @Test
    void imageErrorCannotHoldASuccess() {
        assertThrows(IllegalArgumentException.class, () -> new ImageError(new ImageOutcome.Success("x")));
    }
}
