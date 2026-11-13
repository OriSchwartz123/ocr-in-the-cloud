package dsp.ocr.common;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/**
 * The five message types that travel through SQS (decision 0005). The JSON body has a "type" field whose value is the
 * {@code @JsonTypeName} of the record; Jackson writes it when encoding and uses it to pick the record when decoding.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(NewTask.class),
        @JsonSubTypes.Type(ImageTask.class),
        @JsonSubTypes.Type(OcrResult.class),
        @JsonSubTypes.Type(Done.class),
        @JsonSubTypes.Type(Terminate.class)
})
public sealed interface Message permits NewTask, ImageTask, OcrResult, Done, Terminate {
}
