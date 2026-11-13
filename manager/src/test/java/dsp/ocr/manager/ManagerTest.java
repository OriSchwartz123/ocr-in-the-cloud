package dsp.ocr.manager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ManagerTest {
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    @Test
    void noArgumentsFailsAndNamesAMissingKey() {
        assertEquals(1, Manager.run(new String[0], err));
        assertTrue(errBytes.toString(StandardCharsets.UTF_8).contains("aws.region"));
    }

    @Test
    void validArgumentsReturnZero() {
        String[] args = {"aws.region=us-east-1", "s3.bucket=b", "ami.id=ami-1", "manager.instance.type=t3.small",
                "worker.instance.type=t3.medium", "instances.global.cap=9"};
        assertEquals(0, Manager.run(args, err));
    }

    @Test
    void workerOnlyArgumentIsRejectedByName() {
        String[] args = {"aws.region=us-east-1", "s3.bucket=b", "ami.id=ami-1", "manager.instance.type=t3.small",
                "worker.instance.type=t3.medium", "instances.global.cap=9", "ocr.tessdata=/opt/tessdata"};
        assertEquals(1, Manager.run(args, err));
        assertTrue(errBytes.toString(StandardCharsets.UTF_8).contains("ocr.tessdata"));
    }
}
