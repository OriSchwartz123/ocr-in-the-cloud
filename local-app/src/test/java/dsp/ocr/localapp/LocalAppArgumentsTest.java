package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.localapp.LocalAppArguments.ArgumentException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalAppArgumentsTest {
    @TempDir
    Path dir;

    private String input() throws IOException {
        Path file = dir.resolve("input.txt");
        Files.writeString(file, "http://x/y.png\n");
        return file.toString();
    }

    private String errorFor(String... args) {
        return assertThrows(ArgumentException.class, () -> LocalAppArguments.parse(args)).getMessage();
    }

    @Test
    void fourArguments() throws IOException {
        String in = input();
        LocalAppArguments a = LocalAppArguments.parse(new String[] {in, "out.html", "2", "5"});
        assertEquals(Path.of(in), a.inputFile());
        assertEquals("out.html", a.outputFile());
        assertEquals(2, a.managerClientsN());
        assertEquals(5, a.workerFilesN());
        assertFalse(a.terminate());
    }

    @Test
    void fiveArgumentsWithTerminate() throws IOException {
        assertTrue(LocalAppArguments.parse(new String[] {input(), "out.html", "2", "5", "terminate"}).terminate());
    }

    @Test
    void wrongNumberOfArguments() throws IOException {
        String in = input();
        errorFor(in, "out.html", "2");
        errorFor();
        errorFor(in, "out.html", "2", "5", "terminate", "extra");
    }

    @Test
    void fifthArgumentMustBeTerminate() throws IOException {
        assertTrue(errorFor(input(), "out.html", "2", "5", "terminat").contains("terminat"));
    }

    @Test
    void nValuesMustBePositiveIntegers() throws IOException {
        String in = input();
        assertTrue(errorFor(in, "out.html", "2", "0").contains("worker-files-n"));
        assertTrue(errorFor(in, "out.html", "two", "5").contains("manager-clients-n"));
        assertTrue(errorFor(in, "out.html", "-1", "5").contains("manager-clients-n"));
    }

    @Test
    void inputFileMustExist() {
        assertTrue(errorFor("missing.txt", "out.html", "2", "5").contains("missing.txt"));
    }

    @Test
    void inputMustBeAFileNotADirectory() {
        assertTrue(errorFor(dir.toString(), "out.html", "2", "5").contains(dir.toString()));
    }
}
