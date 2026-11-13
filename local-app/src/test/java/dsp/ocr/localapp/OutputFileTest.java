package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OutputFileTest {
    @TempDir
    Path dir;

    private List<String> filesInDir() throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void writesUtf8AndLeavesNoTemporaryFile() throws IOException {
        Path out = dir.resolve("out.html");
        OutputFile.write(out, w -> w.write("שלום €\n"));
        assertEquals("שלום €\n", Files.readString(out, StandardCharsets.UTF_8));
        assertEquals(List.of("out.html"), filesInDir());
    }

    @Test
    void replacesAnExistingFile() throws IOException {
        Path out = dir.resolve("out.html");
        Files.writeString(out, "old");
        OutputFile.write(out, w -> w.write("new"));
        assertEquals("new", Files.readString(out));
    }

    @Test
    void missingFolderIsAnIOExceptionThatNamesIt() {
        Path out = dir.resolve("missing-folder").resolve("out.html");
        IOException e = assertThrows(IOException.class, () -> OutputFile.write(out, w -> w.write("x")));
        assertTrue(e.getMessage().contains("missing-folder"), e.getMessage());
    }

    @Test
    void failureInTheMiddleCreatesNoOutputAndLeavesNoTemporaryFile() throws IOException {
        Path out = dir.resolve("out.html");
        assertThrows(IOException.class, () -> OutputFile.write(out, w -> {
            w.write("half");
            throw new IOException("disk full");
        }));
        assertEquals(List.of(), filesInDir());
    }

    @Test
    void failureInTheMiddleLeavesAnExistingOutputUnchanged() throws IOException {
        Path out = dir.resolve("out.html");
        Files.writeString(out, "old");
        assertThrows(IllegalStateException.class, () -> OutputFile.write(out, w -> {
            w.write("half");
            throw new IllegalStateException("bug");
        }));
        assertEquals("old", Files.readString(out));
        assertEquals(List.of("out.html"), filesInDir());
        assertFalse(filesInDir().stream().anyMatch(n -> n.startsWith("ocr-")));
    }
}
