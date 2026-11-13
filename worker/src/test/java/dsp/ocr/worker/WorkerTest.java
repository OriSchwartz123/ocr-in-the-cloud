package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkerTest {
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    private String errText() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void noArgumentsFailsAndNamesAMissingKey() {
        assertEquals(1, Worker.run(new String[0], err));
        assertTrue(errText().contains("aws.region"));
    }

    @Test
    void withoutOcrTessdataFailsAndNamesIt() {
        assertEquals(1, Worker.run(WorkerArgumentsTest.with(), err));
        assertTrue(errText().contains("ocr.tessdata"));
    }

    @Test
    void emptyFolderFailsAndNamesTheFileAndTheFolder(@TempDir Path folder) {
        assertEquals(1, Worker.run(WorkerArgumentsTest.with("ocr.tessdata=" + folder), err));
        assertTrue(errText().contains("eng.traineddata"), errText());
        assertTrue(errText().contains(folder.toString()), errText());
    }

    @Test
    void validArgumentsReturnZero() {
        Path tessdata = Tessdata.folderOrSkip();
        assertEquals(0, Worker.run(WorkerArgumentsTest.with("ocr.tessdata=" + tessdata), err), errText());
    }
}
