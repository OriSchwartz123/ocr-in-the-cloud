package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SummaryLineCodecTest {
    private static final String SUCCESS_JSON =
            "{\"lineNumber\":1,\"link\":\"http://example.com/a.png\",\"success\":true,"
                    + "\"textLocation\":{\"bucket\":\"b\",\"key\":\"tasks/T/texts/1\"}}";
    private static final String ERROR_JSON =
            "{\"lineNumber\":2,\"link\":\"http://example.com/missing.png\",\"success\":false,"
                    + "\"errorDescription\":\"HTTP 404\"}";

    private final SummaryLineCodec codec = new SummaryLineCodec();

    private String errorFor(String json) {
        return assertThrows(MessageFormatException.class, () -> codec.decode(json)).getMessage();
    }

    @Test
    void successIsEncodedExactly() {
        SummaryLine line = SummaryLine.success(1, "http://example.com/a.png", new S3Location("b", "tasks/T/texts/1"));
        assertEquals(SUCCESS_JSON, codec.encode(line));
    }

    @Test
    void errorIsEncodedExactly() {
        assertEquals(ERROR_JSON, codec.encode(SummaryLine.error(2, "http://example.com/missing.png", "HTTP 404")));
    }

    @Test
    void bothDecodeBackToEqualRecords() {
        SummaryLine success = SummaryLine.success(1, "http://example.com/a.png", new S3Location("b", "tasks/T/texts/1"));
        SummaryLine error = SummaryLine.error(2, "http://example.com/missing.png", "HTTP 404");
        assertEquals(success, codec.decode(SUCCESS_JSON));
        assertEquals(error, codec.decode(ERROR_JSON));
        assertEquals(success, codec.decode(codec.encode(success)));
    }

    @Test
    void encodedLineHasNoLineBreakEvenWithBreaksInTheDescription() {
        String json = codec.encode(SummaryLine.error(1, "http://x/y", "a\nb"));
        assertFalse(json.contains("\n"));
    }

    @Test
    void bothLocationAndDescriptionIsRejected() {
        String json = "{\"lineNumber\":1,\"link\":\"http://x/y\",\"success\":true,"
                + "\"textLocation\":{\"bucket\":\"b\",\"key\":\"k\"},\"errorDescription\":\"e\"}";
        assertTrue(errorFor(json).contains("errorDescription"));
        String failed = "{\"lineNumber\":1,\"link\":\"http://x/y\",\"success\":false,"
                + "\"textLocation\":{\"bucket\":\"b\",\"key\":\"k\"},\"errorDescription\":\"e\"}";
        assertTrue(errorFor(failed).contains("textLocation"));
    }

    @Test
    void neitherLocationNorDescriptionIsRejected() {
        assertTrue(errorFor("{\"lineNumber\":1,\"link\":\"http://x/y\",\"success\":true}").contains("textLocation"));
        assertTrue(errorFor("{\"lineNumber\":1,\"link\":\"http://x/y\",\"success\":false}").contains("errorDescription"));
    }

    @Test
    void unknownFieldTextIsRejectedByName() {
        String json = "{\"lineNumber\":1,\"link\":\"http://x/y\",\"success\":false,\"errorDescription\":\"e\","
                + "\"text\":\"hello\"}";
        assertTrue(errorFor(json).contains("text"));
    }

    @Test
    void missingLineNumberIsRejectedAndNotZero() {
        String message = errorFor("{\"link\":\"http://x/y\",\"success\":false,\"errorDescription\":\"e\"}");
        assertTrue(message.contains("lineNumber"), message);
    }

    @Test
    void lineNumberZeroIsRejected() {
        String message = errorFor("{\"lineNumber\":0,\"link\":\"http://x/y\",\"success\":false,\"errorDescription\":\"e\"}");
        assertTrue(message.contains("lineNumber"), message);
    }

    @Test
    void emptyLinkIsRejected() {
        String message = errorFor("{\"lineNumber\":1,\"link\":\"\",\"success\":false,\"errorDescription\":\"e\"}");
        assertTrue(message.contains("link"), message);
    }

    @Test
    void textThatIsNotJsonIsRejected() {
        assertTrue(errorFor("not json").contains("not valid JSON"));
        assertTrue(errorFor("").contains("summary line"));
    }

    @Test
    void twoObjectsOnOneLineAreRejected() {
        assertTrue(errorFor(ERROR_JSON + ERROR_JSON).contains("summary line"));
    }

    @Test
    void nullIsRejected() {
        assertTrue(errorFor(null).contains("null"));
    }
}
