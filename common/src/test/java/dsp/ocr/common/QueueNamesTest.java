package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class QueueNamesTest {
    private static final UUID ID = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");

    @Test
    void systemNames() {
        assertEquals("dsp-ocr-input", QueueNames.SYSTEM.input());
        assertEquals("dsp-ocr-response-" + ID, QueueNames.SYSTEM.response(ID));
        assertEquals(53, QueueNames.SYSTEM.response(ID).length());
    }

    @Test
    void theQueuesOfAManager() {
        assertEquals("dsp-ocr-worker-" + ID, QueueNames.SYSTEM.worker(ID));
        assertEquals("dsp-ocr-results-" + ID, QueueNames.SYSTEM.results(ID));
    }

    @Test
    void theQueuesOfAManagerInATestRunFitTheLimit() {
        QueueNames names = new QueueNames("dsp-ocr-test-a1b2c3d4");
        assertEquals("dsp-ocr-test-a1b2c3d4-results-" + ID, names.results(ID));
        assertEquals(66, names.results(ID).length());
        assertEquals(65, names.worker(ID).length());
    }

    @Test
    void theLongestPrefixAllowedStillGivesAllNamesWithinTheLimit() {
        QueueNames names = new QueueNames("a".repeat(34));
        assertEquals(true, names.worker(ID).length() <= 80);
        assertEquals(true, names.results(ID).length() <= 80);
    }

    @Test
    void testPrefixNames() {
        QueueNames names = new QueueNames("dsp-ocr-test-1a2b3c4d");
        assertEquals("dsp-ocr-test-1a2b3c4d-input", names.input());
        assertEquals(67, names.response(ID).length());
    }

    @Test
    void longestAllowedPrefixIsAccepted() {
        QueueNames names = new QueueNames("a".repeat(34));
        assertEquals(80, names.response(ID).length());
    }

    @Test
    void invalidPrefixesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new QueueNames("a".repeat(35)));
        assertThrows(IllegalArgumentException.class, () -> new QueueNames("dsp.ocr"));
        assertThrows(IllegalArgumentException.class, () -> new QueueNames("dsp ocr"));
        assertThrows(IllegalArgumentException.class, () -> new QueueNames(""));
        assertThrows(IllegalArgumentException.class, () -> new QueueNames(null));
    }
}
