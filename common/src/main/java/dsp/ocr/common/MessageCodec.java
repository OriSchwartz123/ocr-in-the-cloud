package dsp.ocr.common;

import com.fasterxml.jackson.annotation.JsonTypeName;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Turns {@link Message}s into JSON message bodies and back. Every failure is a {@link MessageFormatException}.
 * One instance can be shared by all threads: the ObjectMapper is configured once and then only used.
 */
public final class MessageCodec {
    private final ObjectMapper mapper = StrictJson.newMapper();

    /** The JSON message body of the message. */
    public String encode(Message message) {
        try {
            return mapper.writeValueAsString(message);
        } catch (JsonProcessingException e) {
            throw new MessageFormatException("cannot encode message: " + e.getOriginalMessage(), e);
        }
    }

    /** Decodes a body of any message type. */
    public Message decode(String body) {
        if (body == null) {
            throw new MessageFormatException("message body is null");
        }
        Message message;
        try {
            message = mapper.readValue(body, Message.class);
        } catch (JsonProcessingException e) {
            throw formatError(e);
        }
        // Jackson returns null, and does not throw, for the JSON value null.
        if (message == null) {
            throw new MessageFormatException("invalid message: the body is the JSON value null");
        }
        return message;
    }

    /** Decodes a body that must be of the given type; a valid message of another type fails too. */
    public <T extends Message> T decode(String body, Class<T> expected) {
        return expected.cast(decodeOneOf(body, expected));
    }

    /** Decodes a body that must be of one of the given types; a valid message of another type fails too. */
    public Message decodeOneOf(String body, Class<?>... expected) {
        Message message = decode(body);
        for (Class<?> type : expected) {
            if (type.isInstance(message)) {
                return message;
            }
        }
        String expectedNames = Arrays.stream(expected).map(MessageCodec::typeName).collect(Collectors.joining(", "));
        throw new MessageFormatException("expected message type " + expectedNames + " but found "
                + typeName(message.getClass()));
    }

    private static String typeName(Class<?> type) {
        JsonTypeName name = type.getAnnotation(JsonTypeName.class);
        return name == null ? type.getSimpleName() : "'" + name.value() + "'";
    }

    private static MessageFormatException formatError(JsonProcessingException e) {
        // A validation error thrown by a record constructor arrives wrapped by Jackson: report the original.
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof MessageFormatException mfe) {
                return mfe;
            }
        }
        String detail = e instanceof JsonMappingException
                ? "invalid message: " + e.getOriginalMessage()
                : "message body is not valid JSON: " + e.getOriginalMessage();
        return new MessageFormatException(detail, e);
    }
}
