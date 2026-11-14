package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Creation of the messages (spec message-protocol). */
class MessagesTest {
    private static final UUID ID = UUID.randomUUID();
    private static final S3Location LOC = new S3Location("bucket", "key");

    @Test
    void s3LocationRejectsEmptyBucketAndKey() {
        assertThrows(MessageFormatException.class, () -> new S3Location("", "key"));
        assertThrows(MessageFormatException.class, () -> new S3Location("bucket", ""));
        assertThrows(MessageFormatException.class, () -> new S3Location(null, "key"));
    }

    @Test
    void doneWithEmptyKeyFails() {
        assertThrows(MessageFormatException.class, () -> new Done(ID, new S3Location("bucket", "")));
    }

    @Test
    void aFinishedDoneHasTheSummaryFileAndNoError() {
        Done done = new Done(ID, LOC);
        assertEquals(LOC, done.summaryFile());
        assertNull(done.errorDescription());
    }

    @Test
    void aFailedDoneHasTheErrorAndNoSummaryFile() {
        Done done = Done.error(ID, "input file not found: b/tasks/x/input.txt");
        assertEquals("input file not found: b/tasks/x/input.txt", done.errorDescription());
        assertNull(done.summaryFile());
    }

    @Test
    void aDoneWithBothOrNeitherFails() {
        assertThrows(MessageFormatException.class, () -> new Done(ID, LOC, "error"));
        assertThrows(MessageFormatException.class, () -> new Done(ID, null, null));
        assertThrows(MessageFormatException.class, () -> new Done(ID, null, ""));
        assertThrows(MessageFormatException.class, () -> new Done(ID, null));
        assertThrows(MessageFormatException.class, () -> Done.error(ID, ""));
    }

    @Test
    void fieldsReadBack() {
        NewTask n = new NewTask(ID, LOC, "https://queue", 5, 2);
        assertEquals(ID, n.taskId());
        assertEquals(LOC, n.inputFile());
        assertEquals("https://queue", n.responseQueueUrl());
        assertEquals(5, n.workerFilesN());
        assertEquals(2, n.managerClientsN());

        ImageTask i = new ImageTask(ID, 3, "http://x/y.png");
        assertEquals(3, i.lineNumber());
        assertEquals("http://x/y.png", i.link());

        Done d = new Done(ID, LOC);
        assertEquals(LOC, d.summaryFile());

        UUID client = UUID.randomUUID();
        assertEquals(client, new Terminate(client).clientId());
    }

    @Test
    void lineNumberZeroFails() {
        assertThrows(MessageFormatException.class, () -> new ImageTask(ID, 0, "http://x/y.png"));
    }

    @Test
    void nValuesMustBePositive() {
        assertThrows(MessageFormatException.class, () -> new NewTask(ID, LOC, "q", 0, 2));
        assertThrows(MessageFormatException.class, () -> new NewTask(ID, LOC, "q", 5, 0));
    }

    @Test
    void successResult() {
        OcrResult r = OcrResult.success(ID, 1, "http://x", LOC);
        assertTrue(r.success());
        assertEquals(LOC, r.textLocation());
        assertNull(r.errorDescription());
    }

    @Test
    void errorResult() {
        OcrResult r = OcrResult.error(ID, 1, "http://x", "failed after 3 attempts");
        assertFalse(r.success());
        assertEquals("failed after 3 attempts", r.errorDescription());
        assertNull(r.textLocation());
    }

    @Test
    void resultWithBothOrNeitherFails() {
        assertThrows(MessageFormatException.class, () -> new OcrResult(ID, 1, "l", true, LOC, "e"));
        assertThrows(MessageFormatException.class, () -> new OcrResult(ID, 1, "l", false, LOC, "e"));
        assertThrows(MessageFormatException.class, () -> new OcrResult(ID, 1, "l", true, null, null));
        assertThrows(MessageFormatException.class, () -> new OcrResult(ID, 1, "l", false, null, null));
    }

    @Test
    void sameLinkOnTwoLinesAreDifferentMessages() {
        ImageTask a = new ImageTask(ID, 3, "http://x/y.png");
        ImageTask b = new ImageTask(ID, 7, "http://x/y.png");
        assertNotEquals(a, b);
        assertEquals(3, a.lineNumber());
        assertEquals(7, b.lineNumber());
    }
}
