package dsp.ocr.common;

import com.fasterxml.jackson.annotation.JsonTypeName;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * Turns {@link Message}s into JSON message bodies and back. Every failure is a {@link MessageFormatException}.
 * One instance can be shared by all threads: the ObjectMapper is configured once and then only used.
 */
public final class MessageCodec {
    private final ObjectMapper mapper = JsonMapper.builder()
            // Unknown fields fail (the Jackson default, kept on purpose): all components come from one build.
            // A missing field is reported by the record: required numbers carry @JsonProperty(required = true), and a
            // missing object field arrives as null and fails the null check of the constructor.
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            // No silent conversion of 1.5 or "5" to a whole number.
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();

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
        try {
            return mapper.readValue(body, Message.class);
        } catch (JsonProcessingException e) {
            throw formatError(e);
        }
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
