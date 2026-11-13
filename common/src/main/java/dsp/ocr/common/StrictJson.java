package dsp.ocr.common;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;

/**
 * The one strict Jackson configuration, shared by {@link MessageCodec} and {@link SummaryLineCodec} so that the two
 * cannot drift apart (design D1 of local-app-local).
 */
final class StrictJson {
    private StrictJson() {
    }

    static ObjectMapper newMapper() {
        return JsonMapper.builder()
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
    }
}
