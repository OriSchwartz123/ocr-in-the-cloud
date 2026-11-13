package dsp.ocr.common;

import com.fasterxml.jackson.annotation.JsonTypeName;
import java.util.UUID;

/** The manager tells a client that its task is finished and where the summary file is. */
@JsonTypeName("done")
public record Done(UUID taskId, S3Location summaryFile) implements Message {
    public Done {
        Checks.requireId("taskId", taskId);
        Checks.requireLocation("summaryFile", summaryFile);
    }
}
