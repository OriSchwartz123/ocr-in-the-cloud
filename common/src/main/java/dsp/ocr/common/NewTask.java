package dsp.ocr.common;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonTypeName;
import java.util.UUID;

/** A client asks the manager to process an input file. Sent to the shared input queue. */
@JsonTypeName("new-task")
public record NewTask(UUID taskId, S3Location inputFile, String responseQueueUrl, @JsonProperty(required = true) int workerFilesN,
                      @JsonProperty(required = true) int managerClientsN)
        implements Message {
    public NewTask {
        Checks.requireId("taskId", taskId);
        Checks.requireLocation("inputFile", inputFile);
        Checks.requireText("responseQueueUrl", responseQueueUrl);
        Checks.requireAtLeastOne("workerFilesN", workerFilesN);
        Checks.requireAtLeastOne("managerClientsN", managerClientsN);
    }
}
