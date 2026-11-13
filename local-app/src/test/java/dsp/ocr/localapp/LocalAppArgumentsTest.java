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

    @Test
    void outputFolderMustExist() throws IOException {
        assertTrue(errorFor(input(), "missing-folder/out.html", "2", "5").contains("missing-folder"));
    }

    @Test
    void outputInAnExistingFolderIsAccepted() throws IOException {
        String out = dir.resolve("out.html").toString();
        assertEquals(out, LocalAppArguments.parse(new String[] {input(), out, "2", "5"}).outputFile());
    }

    @Test
    void outputWithNoFolderIsAccepted() throws IOException {
        // A name with no folder refers to the working directory, which exists.
        assertEquals("out.html", LocalAppArguments.parse(new String[] {input(), "out.html", "2", "5"}).outputFile());
    }

    @Test
    void emptyOutputNameIsRejected() throws IOException {
        assertTrue(errorFor(input(), "", "2", "5").contains("outputFileName"));
    }

    @Test
    void outputThatIsTheInputFileByAnotherNameIsRejected() throws IOException {
        String in = input();
        Path other = dir.resolve(".").resolve("input.txt");
        String message = errorFor(in, other.toString(), "2", "5");
        assertTrue(message.contains(other.toString()) && message.contains(in), message);
        assertEquals("http://x/y.png\n", Files.readString(Path.of(in)));
    }

    @Test
    void outputThatIsAnExistingFolderIsRejectedAndUnchanged() throws IOException {
        Path folder = Files.createDirectory(dir.resolve("samples"));
        String message = errorFor(input(), folder.toString(), "2", "5");
        assertTrue(message.contains(folder.toString()), message);
        assertTrue(Files.isDirectory(folder));
    }

    @Test
    void existingOutputFileIsAccepted() throws IOException {
        Path out = Files.writeString(dir.resolve("out.html"), "old");
        assertEquals(out.toString(), LocalAppArguments.parse(new String[] {input(), out.toString(), "2", "5"}).outputFile());
    }

    @Test
    void outputIsCheckedAfterTheInputFile() {
        assertTrue(errorFor("missing.txt", "missing-folder/out.html", "2", "5").contains("missing.txt"));
    }
}
