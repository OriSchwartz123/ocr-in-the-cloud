package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.S3Location;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalFolderTextReaderTest {
    @TempDir
    Path root;

    private Path put(String bucket, String key, byte[] bytes) throws IOException {
        Path file = root.resolve(bucket).resolve(key);
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
        return file;
    }

    @Test
    void returnsTheTextExactly() throws IOException {
        String text = "line 1\r\nline 2\nשלום €\n";
        put("b", "tasks/T/texts/1", text.getBytes(StandardCharsets.UTF_8));
        Optional<String> read = new LocalFolderTextReader(root).read(new S3Location("b", "tasks/T/texts/1"));
        assertEquals(Optional.of(text), read);
    }

    @Test
    void missingFileGivesEmpty() throws IOException {
        assertEquals(Optional.empty(), new LocalFolderTextReader(root).read(new S3Location("b", "nothing")));
    }

    @Test
    void invalidUtf8IsAnIOExceptionAndNeverReplaced() throws IOException {
        put("b", "bad", new byte[] {'a', (byte) 0xFF, 'b'});
        assertThrows(IOException.class, () -> new LocalFolderTextReader(root).read(new S3Location("b", "bad")));
    }

    @Test
    void keyOutsideTheRootIsRefused() {
        // <root>/b/../../x is the parent folder of the root.
        IOException e = assertThrows(IOException.class,
                () -> new LocalFolderTextReader(root).read(new S3Location("b", "../../x")));
        assertTrue(e.getMessage().contains("outside"), e.getMessage());
    }
}
