package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DecodeFailureTest {
    private static final MessageFormatException ERROR = new MessageFormatException("bad thing");

    @Test
    void lineHasQueueMessageIdErrorAndBody() {
        String line = DecodeFailure.logLine("worker-queue", "sqs-id-1", ERROR, "hello");
        assertTrue(line.contains("worker-queue"), line);
        assertTrue(line.contains("sqs-id-1"), line);
        assertTrue(line.contains("bad thing"), line);
        assertTrue(line.contains("hello"), line);
    }

    @Test
    void longBodyIsCutToFirst500() {
        String body = "a".repeat(500) + "z".repeat(9_500);
        String line = DecodeFailure.logLine("q", "id", ERROR, body);
        assertTrue(line.contains("a".repeat(500)), "first 500 characters are there");
        assertFalse(line.contains("z"), "nothing after the first 500");
    }

    @Test
    void shortBodyAppearsWhole() {
        String body = "x".repeat(499);
        assertTrue(DecodeFailure.logLine("q", "id", ERROR, body).endsWith("body=" + body));
        String exact = "y".repeat(500);
        assertEquals(exact, DecodeFailure.logLine("q", "id", ERROR, exact).substring(
                DecodeFailure.logLine("q", "id", ERROR, exact).indexOf("body=") + 5));
    }
}
