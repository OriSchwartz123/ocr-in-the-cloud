package dsp.ocr.common;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonTypeName;
import java.util.UUID;

/** One image to process. The image is identified by its task and its 1-based line number, not by its link (0005). */
@JsonTypeName("image-task")
public record ImageTask(UUID taskId, @JsonProperty(required = true) int lineNumber, String link) implements Message {
    public ImageTask {
        Checks.requireId("taskId", taskId);
        Checks.requireAtLeastOne("lineNumber", lineNumber);
        Checks.requireText("link", link);
    }
}
