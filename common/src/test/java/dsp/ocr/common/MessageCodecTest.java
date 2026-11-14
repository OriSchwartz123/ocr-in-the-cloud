package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MessageCodecTest {
    private static final UUID ID = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final S3Location LOC = new S3Location("bucket", "key");

    private final MessageCodec codec = new MessageCodec();

    static List<Message> samples() {
        return List.of(
                new NewTask(ID, LOC, "https://queue", 5, 2),
                new ImageTask(ID, 3, "http://x/y.png"),
                OcrResult.success(ID, 3, "http://x/y.png", LOC),
                OcrResult.error(ID, 3, "http://x/y.png", "failed after 3 attempts"),
                new Done(ID, LOC),
                Done.error(ID, "input file not found: bucket/key"),
                new Terminate(ID));
    }

    @Test
    void roundTripForEveryType() {
        for (Message m : samples()) {
            Message back = codec.decode(codec.encode(m));
            assertEquals(m, back);
            assertEquals(m.getClass(), back.getClass());
        }
    }

    @Test
    void imageTaskBodyHasTypeAndItsThreeFields() {
        String body = codec.encode(new ImageTask(ID, 3, "http://x/y.png"));
        assertTrue(body.contains("\"type\":\"image-task\""), body);
        assertTrue(body.contains("\"taskId\":\"" + ID + "\""), body);
        assertTrue(body.contains("\"lineNumber\":3"), body);
        assertTrue(body.contains("\"link\":\"http://x/y.png\""), body);
    }

    @Test
    void wireNames() {
        assertTrue(codec.encode(new NewTask(ID, LOC, "q", 5, 2)).contains("\"type\":\"new-task\""));
        assertTrue(codec.encode(new NewTask(ID, LOC, "q", 5, 2)).contains("\"inputFile\":{\"bucket\":\"bucket\",\"key\":\"key\"}"));
        assertTrue(codec.encode(OcrResult.success(ID, 1, "l", LOC)).contains("\"type\":\"ocr-result\""));
        assertTrue(codec.encode(new Done(ID, LOC)).contains("\"type\":\"done\""));
        assertTrue(codec.encode(new Done(ID, LOC)).contains("\"summaryFile\""));
        assertTrue(codec.encode(new Terminate(ID)).contains("\"type\":\"terminate\""));
        assertTrue(codec.encode(new Terminate(ID)).contains("\"clientId\""));
    }

    @Test
    void aFinishedDoneBodyHasNoErrorDescription() {
        String body = codec.encode(new Done(ID, LOC));
        assertTrue(!body.contains("errorDescription"), body);
    }

    @Test
    void aFailedDoneBodyHasNoSummaryFile() {
        String body = codec.encode(Done.error(ID, "boom"));
        assertTrue(body.contains("\"errorDescription\":\"boom\""), body);
        assertTrue(!body.contains("summaryFile"), body);
    }

    @Test
    void aDoneBodyWithBothOrNeitherFieldFailsToDecode() {
        String loc = "\"summaryFile\":{\"bucket\":\"b\",\"key\":\"k\"}";
        assertFails("{\"type\":\"done\",\"taskId\":\"" + ID + "\"," + loc + ",\"errorDescription\":\"x\"}");
        assertFails("{\"type\":\"done\",\"taskId\":\"" + ID + "\"}");
    }

    @Test
    void errorResultBodyHasNoTextLocation() {
        String body = codec.encode(OcrResult.error(ID, 1, "l", "boom"));
        assertTrue(body.contains("\"success\":false"), body);
        assertTrue(body.contains("\"errorDescription\":\"boom\""), body);
        assertTrue(!body.contains("textLocation"), body);
    }

    @Test
    void decodeWithoutKnowingTheType() {
        Message m = codec.decode("{\"type\":\"done\",\"taskId\":\"" + ID + "\",\"summaryFile\":{\"bucket\":\"b\",\"key\":\"k\"}}");
        assertInstanceOf(Done.class, m);
    }

    private void assertFails(String body) {
        assertThrows(MessageFormatException.class, () -> codec.decode(body), body);
    }

    @Test
    void invalidBodiesFail() {
        assertFails("hello");
        assertFails("");
        assertFails(null);
        assertFails("{}");
        assertFails("{\"type\":\"bogus\"}");
        // missing responseQueueUrl
        assertFails("{\"type\":\"new-task\",\"taskId\":\"" + ID
                + "\",\"inputFile\":{\"bucket\":\"b\",\"key\":\"k\"},\"workerFilesN\":5,\"managerClientsN\":2}");
        // unknown field
        assertFails("{\"type\":\"image-task\",\"taskId\":\"" + ID + "\",\"lineNumber\":1,\"link\":\"l\",\"text\":\"abc\"}");
        // task ID is not a UUID
        assertFails("{\"type\":\"done\",\"taskId\":\"abc\",\"summaryFile\":{\"bucket\":\"b\",\"key\":\"k\"}}");
        // line number 0, and missing line number
        assertFails("{\"type\":\"image-task\",\"taskId\":\"" + ID + "\",\"lineNumber\":0,\"link\":\"l\"}");
        assertFails("{\"type\":\"image-task\",\"taskId\":\"" + ID + "\",\"link\":\"l\"}");
        // workerFilesN 0
        assertFails("{\"type\":\"new-task\",\"taskId\":\"" + ID + "\",\"inputFile\":{\"bucket\":\"b\",\"key\":\"k\"},"
                + "\"responseQueueUrl\":\"q\",\"workerFilesN\":0,\"managerClientsN\":2}");
        // not a whole number
        assertFails("{\"type\":\"image-task\",\"taskId\":\"" + ID + "\",\"lineNumber\":1.5,\"link\":\"l\"}");
        // trailing text
        assertFails("{\"type\":\"terminate\",\"clientId\":\"" + ID + "\"} extra");
    }

    @Test
    void ocrResultWithBothOrNeitherFails() {
        String head = "{\"type\":\"ocr-result\",\"taskId\":\"" + ID + "\",\"lineNumber\":1,\"link\":\"l\",";
        assertFails(head + "\"success\":true,\"textLocation\":{\"bucket\":\"b\",\"key\":\"k\"},\"errorDescription\":\"e\"}");
        assertFails(head + "\"success\":true}");
        assertFails(head + "\"success\":false}");
        assertFails(head + "\"success\":false,\"textLocation\":{\"bucket\":\"b\",\"key\":\"k\"},\"errorDescription\":\"e\"}");
    }

    @Test
    void unknownTypeErrorNamesIt() {
        MessageFormatException e = assertThrows(MessageFormatException.class, () -> codec.decode("{\"type\":\"bogus\"}"));
        assertTrue(e.getMessage().contains("bogus"), e.getMessage());
    }

    @Test
    void expectedTypeMismatchNamesBothTypes() {
        String terminate = codec.encode(new Terminate(ID));
        MessageFormatException e = assertThrows(MessageFormatException.class, () -> codec.decode(terminate, ImageTask.class));
        assertTrue(e.getMessage().contains("image-task") && e.getMessage().contains("terminate"), e.getMessage());
    }

    @Test
    void decodeWithExpectedTypeReturnsIt() {
        ImageTask t = new ImageTask(ID, 2, "l");
        assertEquals(t, codec.decode(codec.encode(t), ImageTask.class));
    }

    @Test
    void decodeOneOf() {
        String terminate = codec.encode(new Terminate(ID));
        assertInstanceOf(Terminate.class, codec.decodeOneOf(terminate, NewTask.class, Terminate.class));
        String result = codec.encode(OcrResult.error(ID, 1, "l", "e"));
        assertThrows(MessageFormatException.class, () -> codec.decodeOneOf(result, NewTask.class, Terminate.class));
    }
}
