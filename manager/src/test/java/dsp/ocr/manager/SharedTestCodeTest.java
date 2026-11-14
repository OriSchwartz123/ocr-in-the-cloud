package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import org.junit.jupiter.api.Test;

/** The manager's tests can use the fakes of the shared module through its test JAR (manager-core, task 2.1). */
class SharedTestCodeTest {
    @Test
    void theFakeSqsOfTheSharedTestCodeIsAvailable() {
        FakeSqs sqs = new FakeSqs();
        String url = new Queues(sqs).createInputQueue(QueueNames.SYSTEM);
        assertTrue(sqs.queueExists(url));
    }
}
