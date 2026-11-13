package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.SettingsException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class WorkerArgumentsTest {
    static String[] with(String... extra) {
        List<String> args = new ArrayList<>(List.of("aws.region=us-east-1", "s3.bucket=b", "ami.id=ami-1",
                "manager.instance.type=t3.small", "worker.instance.type=t3.medium", "instances.global.cap=9"));
        args.addAll(List.of(extra));
        return args.toArray(new String[0]);
    }

    private static String errorOf(String... extra) {
        return assertThrows(SettingsException.class, () -> WorkerArguments.parse(with(extra))).getMessage();
    }

    @Test
    void forwardSlashPathIsAccepted() {
        WorkerArguments a = WorkerArguments.parse(with("ocr.tessdata=C:/dev/dsp-ass1/tessdata"));
        assertEquals(Path.of("C:/dev/dsp-ass1/tessdata"), a.tessdata());
        assertEquals("us-east-1", a.settings().awsRegion());
    }

    @Test
    void backslashPathIsAccepted() {
        WorkerArguments a = WorkerArguments.parse(with("ocr.tessdata=C:\\dev\\dsp-ass1\\tessdata"));
        assertEquals("C:\\dev\\dsp-ass1\\tessdata", a.tessdata().toString().replace('/', '\\'));
    }

    @Test
    void valueWithASpaceIsRejected() {
        assertTrue(errorOf("ocr.tessdata=C:\\My Files\\tessdata").contains("ocr.tessdata"));
    }

    @Test
    void emptyValueIsRejected() {
        assertTrue(errorOf("ocr.tessdata=").contains("ocr.tessdata"));
    }

    @Test
    void missingArgumentIsRejected() {
        assertTrue(errorOf().contains("ocr.tessdata"));
    }

    @Test
    void secondArgumentIsRejected() {
        assertTrue(errorOf("ocr.tessdata=/a", "ocr.tessdata=/b").contains("ocr.tessdata"));
    }

    @Test
    void otherUnknownKeysAreStillRejectedByName() {
        assertTrue(errorOf("ocr.tessdata=/a", "bogus.key=1").contains("bogus.key"));
    }
}
