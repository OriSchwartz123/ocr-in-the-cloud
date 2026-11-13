package dsp.ocr.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Turns a {@link SummaryLine} into one line of JSON and back (0017). The manager writes with it and the local
 * application reads with it. Every failure is a {@link MessageFormatException}. One instance can be shared by all threads.
 */
public final class SummaryLineCodec {
    private final ObjectMapper mapper = StrictJson.newMapper();

    /** One JSON object, with no line break. */
    public String encode(SummaryLine line) {
        try {
            return mapper.writeValueAsString(line);
        } catch (JsonProcessingException e) {
            throw new MessageFormatException("cannot encode summary line: " + e.getOriginalMessage(), e);
        }
    }

    public SummaryLine decode(String line) {
        if (line == null) {
            throw new MessageFormatException("summary line is null");
        }
        SummaryLine decoded;
        try {
            decoded = mapper.readValue(line, SummaryLine.class);
        } catch (JsonProcessingException e) {
            throw formatError(e);
        }
        // Jackson returns null, and does not throw, for the JSON value null.
        if (decoded == null) {
            throw new MessageFormatException("invalid summary line: the line is the JSON value null");
        }
        return decoded;
    }

    private static MessageFormatException formatError(JsonProcessingException e) {
        // A validation error thrown by the record constructor arrives wrapped by Jackson: report the original.
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof MessageFormatException mfe) {
                return mfe;
            }
        }
        String detail = e instanceof JsonMappingException
                ? "invalid summary line: " + e.getOriginalMessage()
                : "summary line is not valid JSON: " + e.getOriginalMessage();
        return new MessageFormatException(detail, e);
    }
}
