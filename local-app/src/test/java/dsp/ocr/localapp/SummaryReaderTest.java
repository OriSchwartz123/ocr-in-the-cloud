package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.S3Location;
import dsp.ocr.common.SummaryLine;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import org.junit.jupiter.api.Test;

class SummaryReaderTest {
    private static final String L1 = "{\"lineNumber\":1,\"link\":\"http://x/1\",\"success\":true,"
            + "\"textLocation\":{\"bucket\":\"b\",\"key\":\"k1\"}}";
    private static final String L2 = "{\"lineNumber\":2,\"link\":\"http://x/2\",\"success\":false,"
            + "\"errorDescription\":\"HTTP 404\"}";
    private static final String L3 = "{\"lineNumber\":3,\"link\":\"http://x/3\",\"success\":true,"
            + "\"textLocation\":{\"bucket\":\"b\",\"key\":\"k3\"}}";

    private static List<SummaryLine> read(String content) throws IOException {
        return new SummaryReader().read(new BufferedReader(new StringReader(content)));
    }

    private static String errorFor(String content) {
        return assertThrows(SummaryException.class, () -> read(content)).getMessage();
    }

    @Test
    void threeLinesAreReadInOrder() throws IOException {
        List<SummaryLine> lines = read(L1 + "\n" + L2 + "\n" + L3);
        assertEquals(List.of(
                SummaryLine.success(1, "http://x/1", new S3Location("b", "k1")),
                SummaryLine.error(2, "http://x/2", "HTTP 404"),
                SummaryLine.success(3, "http://x/3", new S3Location("b", "k3"))), lines);
    }

    @Test
    void oneEmptyLineAtTheEndIsIgnored() throws IOException {
        assertEquals(3, read(L1 + "\n" + L2 + "\n" + L3 + "\n").size());
        assertEquals(3, read(L1 + "\r\n" + L2 + "\r\n" + L3 + "\r\n").size());
    }

    @Test
    void emptySummaryHasNoLines() throws IOException {
        assertEquals(0, read("").size());
    }

    @Test
    void emptyLineInTheMiddleIsAnError() {
        String message = errorFor(L1 + "\n\n" + L3);
        assertTrue(message.startsWith("summary file line 2"), message);
    }

    @Test
    void twoEmptyLinesAtTheEndAreAnError() {
        assertTrue(errorFor(L1 + "\n\n\n").startsWith("summary file line 2"));
    }

    @Test
    void invalidLineIsNamedByItsLineInTheFile() {
        String message = errorFor(L1 + "\nnot json\n" + L3);
        assertTrue(message.startsWith("summary file line 2: "), message);
        assertTrue(message.contains("not valid JSON"), message);
    }

    @Test
    void invalidFieldKeepsTheReasonOfTheCodec() {
        String message = errorFor(L1 + "\n{\"lineNumber\":2,\"link\":\"x\",\"success\":false}\n");
        assertTrue(message.startsWith("summary file line 2: "), message);
        assertTrue(message.contains("errorDescription"), message);
    }

    @Test
    void repeatedLineNumberIsAnErrorThatNamesBoth() {
        String message = errorFor(L1 + "\n" + L1);
        assertTrue(message.startsWith("summary file line 2: "), message);
        assertTrue(message.contains("line number 1") && message.contains("the line number 1 before"), message);
    }

    @Test
    void decreasingLineNumberIsAnErrorThatNamesBoth() {
        String message = errorFor(L1 + "\n" + L3 + "\n" + L2);
        assertTrue(message.startsWith("summary file line 3: "), message);
        assertTrue(message.contains("line number 2") && message.contains("line number 3 before"), message);
    }

    @Test
    void gapsInLineNumbersAreAllowed() throws IOException {
        // The client does not know which line numbers to expect (design Non-Goals).
        assertEquals(2, read(L1 + "\n" + L3).size());
    }
}
