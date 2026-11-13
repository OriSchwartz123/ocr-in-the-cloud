package dsp.ocr.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonTypeName;
import java.util.UUID;

/**
 * The result of one image: a success with the S3 location of the text, or an error with a description, never both.
 * The field that does not apply is null and is not written. Use {@link #success} and {@link #error} in code.
 */
@JsonTypeName("ocr-result")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record OcrResult(UUID taskId, @JsonProperty(required = true) int lineNumber, String link,
                        @JsonProperty(required = true) boolean success, S3Location textLocation,
                        String errorDescription) implements Message {
    public OcrResult {
        Checks.requireId("taskId", taskId);
        Checks.requireAtLeastOne("lineNumber", lineNumber);
        Checks.requireText("link", link);
        if (success) {
            Checks.requireLocation("textLocation", textLocation);
            if (errorDescription != null) {
                throw new MessageFormatException("a successful OCR result must not have an errorDescription");
            }
        } else {
            Checks.requireText("errorDescription", errorDescription);
            if (textLocation != null) {
                throw new MessageFormatException("a failed OCR result must not have a textLocation");
            }
        }
    }

    public static OcrResult success(UUID taskId, int lineNumber, String link, S3Location textLocation) {
        return new OcrResult(taskId, lineNumber, link, true, textLocation, null);
    }

    public static OcrResult error(UUID taskId, int lineNumber, String link, String errorDescription) {
        return new OcrResult(taskId, lineNumber, link, false, null, errorDescription);
    }
}
