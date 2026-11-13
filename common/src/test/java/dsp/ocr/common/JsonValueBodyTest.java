package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A message body or summary line that is a JSON value but not an object must fail with a MessageFormatException, and
 * never return null or fail with another kind of error (fix-summary-errors, spec message-protocol and storage-layout).
 */
class JsonValueBodyTest {
    private final MessageCodec messages = new MessageCodec();
    private final SummaryLineCodec lines = new SummaryLineCodec();

    @ParameterizedTest
    @ValueSource(strings = {"null", " null ", "[]", "123", "\"x\"", "true"})
    void messageCodecRejectsEveryNonObjectWithDecode(String body) {
        assertThrows(MessageFormatException.class, () -> messages.decode(body));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", " null ", "[]", "123", "\"x\"", "true"})
    void messageCodecRejectsEveryNonObjectWithAnExpectedType(String body) {
        assertThrows(MessageFormatException.class, () -> messages.decode(body, Done.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", " null ", "[]", "123", "\"x\"", "true"})
    void messageCodecRejectsEveryNonObjectWithDecodeOneOf(String body) {
        assertThrows(MessageFormatException.class, () -> messages.decodeOneOf(body, Done.class, Terminate.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", " null ", "[]", "123", "\"x\"", "true"})
    void summaryLineCodecRejectsEveryNonObject(String line) {
        assertThrows(MessageFormatException.class, () -> lines.decode(line));
    }
}
