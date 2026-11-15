package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import org.junit.jupiter.api.Test;

/** Task 2.1: a scope built for a test never has the system's prefix or the system's tag alone. */
class TestCleanupScopeTest {
    @Test
    void aScopeWithoutARunIdIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> TestCleanupScope.forRun("dsp-ocr-", "r", "dsp-ocr-test-r", "dsp-ocr-test-r-x"));
        assertThrows(IllegalArgumentException.class, () -> TestCleanupScope.forRun("dsp-ocr-test-", "r", "dsp-ocr-test-r", "dsp-ocr-test-r-x"));
        assertThrows(IllegalArgumentException.class, () -> TestCleanupScope.forRun("dsp-ocr-test-r", "", "dsp-ocr-test-r", "dsp-ocr-test-r-x"));
        assertThrows(IllegalArgumentException.class, () -> TestCleanupScope.forRun("dsp-ocr-test-r", "r", "dsp-ocr-me", "dsp-ocr-test-r-x"));
        assertThrows(IllegalArgumentException.class, () -> TestCleanupScope.forRun("dsp-ocr-test-r", "r", "dsp-ocr-test-r", "dsp-ocr-test-"));
    }

    @Test
    void aScopeOfOneRunIsAccepted() {
        assertDoesNotThrow(() -> TestCleanupScope.forRun("dsp-ocr-test-r", "r", "dsp-ocr-test-r", "dsp-ocr-test-r-x"));
    }
}
