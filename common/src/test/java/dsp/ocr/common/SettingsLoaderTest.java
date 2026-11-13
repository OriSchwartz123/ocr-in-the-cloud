package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsLoaderTest {
    @TempDir
    Path dir;

    private Path writeValidFile() throws IOException {
        Path file = dir.resolve("app.properties");
        Files.writeString(file, "# comment\n"
                + "aws.region=us-west-2\n"
                + "s3.bucket=my-bucket\n"
                + "ami.id=ami-0abc\n"
                + "manager.instance.type=t3.small\n"
                + "worker.instance.type=t3.medium\n"
                + "instances.global.cap=9\n", StandardCharsets.UTF_8);
        return file;
    }

    @Test
    void validFile() throws IOException {
        Settings s = SettingsLoader.fromFile(writeValidFile());
        assertEquals("us-west-2", s.awsRegion());
        assertEquals(9, s.instancesGlobalCap());
    }

    @Test
    void fileWithOcrTessdataIsRejectedAsUnknownKey() throws IOException {
        Path file = writeValidFile();
        Files.writeString(file, "ocr.tessdata=/opt/tessdata\n", StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.APPEND);
        SettingsException e = assertThrows(SettingsException.class, () -> SettingsLoader.fromFile(file));
        assertTrue(e.getMessage().contains("ocr.tessdata"), e.getMessage());
    }

    @Test
    void missingFileSaysToCopyTheExample() {
        SettingsException e = assertThrows(SettingsException.class, () -> SettingsLoader.fromFile(dir.resolve("none.properties")));
        assertTrue(e.getMessage().contains("config/app.properties.example"), e.getMessage());
    }

    @Test
    void argumentWithoutEqualsIsNamed() {
        SettingsException e = assertThrows(SettingsException.class, () -> SettingsLoader.fromArguments(new String[] {"s3.bucket"}));
        assertTrue(e.getMessage().contains("s3.bucket"), e.getMessage());
    }

    @Test
    void keyGivenTwiceIsNamed() {
        SettingsException e = assertThrows(SettingsException.class,
                () -> SettingsLoader.fromArguments(new String[] {"s3.bucket=a", "s3.bucket=b"}));
        assertTrue(e.getMessage().contains("s3.bucket"), e.getMessage());
    }

    @Test
    void noArgumentsNamesMissingKeys() {
        SettingsException e = assertThrows(SettingsException.class, () -> SettingsLoader.fromArguments(new String[0]));
        assertTrue(e.getMessage().contains("aws.region"), e.getMessage());
    }

    @Test
    void roundTripFileToArgumentsToSettings() throws IOException {
        Settings first = SettingsLoader.fromFile(writeValidFile());
        List<String> arguments = SettingsLoader.toArguments(first);
        assertEquals(6, arguments.size());
        assertEquals("aws.region=us-west-2", arguments.get(0));
        Settings second = SettingsLoader.fromArguments(arguments.toArray(new String[0]));
        assertEquals(first, second);
    }

    @Test
    void exampleFileFailsWithAMissingValue() {
        // Tests run with the module folder as working directory.
        Path example = Path.of("..", "config", "app.properties.example");
        SettingsException e = assertThrows(SettingsException.class, () -> SettingsLoader.fromFile(example));
        assertTrue(e.getMessage().contains("missing"), e.getMessage());
    }
}
