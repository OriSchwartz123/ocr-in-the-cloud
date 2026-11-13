package dsp.ocr.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One line of the summary file (0017): the result of one image, with its link. A success has the S3 location of the
 * text, an error has a description, never both. The field that does not apply is null and is not written. It has no
 * {@code type} and no {@code taskId}: it is not a message. Use {@link #success} and {@link #error} in code.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record SummaryLine(@JsonProperty(required = true) int lineNumber, String link,
                          @JsonProperty(required = true) boolean success, S3Location textLocation,
                          String errorDescription) {
    public SummaryLine {
        Checks.requireAtLeastOne("lineNumber", lineNumber);
        Checks.requireText("link", link);
        if (success) {
            Checks.requireLocation("textLocation", textLocation);
            if (errorDescription != null) {
                throw new MessageFormatException("a successful summary line must not have an errorDescription");
            }
        } else {
            Checks.requireText("errorDescription", errorDescription);
            if (textLocation != null) {
                throw new MessageFormatException("a failed summary line must not have a textLocation");
            }
        }
    }

    public static SummaryLine success(int lineNumber, String link, S3Location textLocation) {
        return new SummaryLine(lineNumber, link, true, textLocation, null);
    }

    public static SummaryLine error(int lineNumber, String link, String errorDescription) {
        return new SummaryLine(lineNumber, link, false, null, errorDescription);
    }
}
