package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TesseractEngineTest {
    @TempDir
    Path temp;

    private Path file(String name, byte[] content) throws Exception {
        Path path = temp.resolve(name);
        Files.write(path, content);
        return path;
    }

    private String permanentDescription(TesseractEngine engine, Path image) {
        ImageError e = assertThrows(ImageError.class, () -> engine.recognize(image));
        return ((ImageOutcome.PermanentError) e.outcome()).description();
    }

    @Test
    void recognizesText() throws Exception {
        try (TesseractEngine engine = new TesseractEngine(Tessdata.folderOrSkip())) {
            assertTrue(engine.recognize(file("hello.png", TestImages.text("HELLO"))).contains("HELLO"));
        }
    }

    @Test
    void blankImageIsASuccessWithNoText() throws Exception {
        try (TesseractEngine engine = new TesseractEngine(Tessdata.folderOrSkip())) {
            assertTrue(engine.recognize(file("blank.png", TestImages.blank())).isBlank());
        }
    }

    @Test
    void imageWithTooManyPixelsIsRefusedBeforeDecoding() throws Exception {
        Path big = file("big.png", TestImages.solid(6000, 5000));
        assertTrue(Files.size(big) < 1024 * 1024);
        try (TesseractEngine engine = new TesseractEngine(Tessdata.folderOrSkip())) {
            assertTrue(permanentDescription(engine, big).startsWith("image too large"));
        }
    }

    @Test
    void htmlAndEmptyFilesAreNotImages() throws Exception {
        try (TesseractEngine engine = new TesseractEngine(Tessdata.folderOrSkip())) {
            assertEquals("not an image", permanentDescription(engine, file("a.html", "<html>hi</html>".getBytes(StandardCharsets.UTF_8))));
            assertEquals("not an image", permanentDescription(engine, file("empty", new byte[0])));
        }
    }

    @Test
    void oneEngineRecognizesTwoImagesWithOneInit() throws Exception {
        try (TesseractEngine engine = new TesseractEngine(Tessdata.folderOrSkip())) {
            assertTrue(engine.recognize(file("1.png", TestImages.text("HELLO"))).contains("HELLO"));
            assertTrue(engine.recognize(file("2.png", TestImages.text("WORLD"))).contains("WORLD"));
            assertEquals(1, engine.initCalls());
        }
    }

    @Test
    void twoEnginesAreIndependent() throws Exception {
        Path tessdata = Tessdata.folderOrSkip();
        Path hello = file("hello.png", TestImages.text("HELLO"));
        TesseractEngine first = new TesseractEngine(tessdata);
        try (TesseractEngine second = new TesseractEngine(tessdata)) {
            assertTrue(first.recognize(hello).contains("HELLO"));
            assertTrue(second.recognize(hello).contains("HELLO"));
            first.close();
            assertTrue(second.recognize(hello).contains("HELLO"));
        } finally {
            first.close();
        }
    }

    @Test
    void hasNoStaticMutableField() {
        for (Field field : TesseractEngine.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                assertTrue(Modifier.isFinal(field.getModifiers()), "static field is not final: " + field.getName());
            }
        }
        assertFalse(TesseractEngine.class.getDeclaredFields().length == 0);
    }

    @Test
    void folderWithoutLanguageDataFailsAndNamesTheFolder() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> new TesseractEngine(temp));
        assertTrue(e.getMessage().contains(temp.toString()), e.getMessage());
    }
}
