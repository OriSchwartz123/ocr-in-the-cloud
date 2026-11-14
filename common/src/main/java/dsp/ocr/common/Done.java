package dsp.ocr.common;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonTypeName;
import java.util.UUID;

/**
 * The manager tells a client that its task is finished and where the summary file is, or that it could not process the
 * task and why (0005, "A task that could not be processed"). Exactly one of the two: the field that does not apply is
 * null and is not written, as in {@link OcrResult}.
 */
@JsonTypeName("done")
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Done(UUID taskId, S3Location summaryFile, String errorDescription) implements Message {
    public Done {
        Checks.requireId("taskId", taskId);
        if (summaryFile != null && errorDescription != null) {
            throw new MessageFormatException("a done message must not have both a summaryFile and an errorDescription");
        }
        if (summaryFile == null) {
            Checks.requireText("errorDescription", errorDescription); // neither field: a done message of nothing
        }
    }

    /** A finished task: the S3 location of its summary file. */
    public Done(UUID taskId, S3Location summaryFile) {
        this(taskId, Checks.requireLocation("summaryFile", summaryFile), null);
    }

    /** A task that the manager could not process, with a non-empty description of why. */
    public static Done error(UUID taskId, String errorDescription) {
        return new Done(taskId, null, errorDescription);
    }
}
