package dsp.ocr.common;

import com.fasterxml.jackson.annotation.JsonTypeName;
import java.util.UUID;

/** A client asks the manager to terminate once all tasks are done. */
@JsonTypeName("terminate")
public record Terminate(UUID clientId) implements Message {
    public Terminate {
        Checks.requireId("clientId", clientId);
    }
}
