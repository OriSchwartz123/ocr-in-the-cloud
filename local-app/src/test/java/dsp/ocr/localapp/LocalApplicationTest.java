package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LocalApplicationTest {
    @TempDir
    Path dir;

    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    private String err() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    private String input() throws IOException {
        Path file = dir.resolve("input.txt");
        Files.writeString(file, "http://x/y.png\n");
        return file.toString();
    }

    private Path settingsWithCap(String cap) throws IOException {
        Path file = dir.resolve("app.properties");
        Files.writeString(file, "aws.region=us-east-1\ns3.bucket=b\nami.id=ami-1\n"
                + "manager.instance.type=t3.small\nworker.instance.type=t3.medium\ninstances.global.cap=" + cap + "\n");
        return file;
    }

    @Test
    void badArgumentsPrintUsageEvenWithoutSettingsFile() throws IOException {
        int status = LocalApplication.run(new String[] {input(), "out.html", "2"}, dir.resolve("none.properties"), err);
        assertEquals(1, status);
        assertTrue(err().contains(LocalAppArguments.USAGE), err());
        assertTrue(!err().contains("Settings error"), err());
    }

    @Test
    void noArgumentsPrintUsage() {
        assertEquals(1, LocalApplication.run(new String[0], dir.resolve("none.properties"), err));
        assertTrue(err().contains(LocalAppArguments.USAGE), err());
    }

    @Test
    void capOf25Fails() throws IOException {
        int status = LocalApplication.run(new String[] {input(), "out.html", "2", "5"}, settingsWithCap("25"), err);
        assertEquals(1, status);
        assertTrue(err().contains("instances.global.cap"), err());
    }

    @Test
    void missingSettingsFileSaysToCopyTheExample() throws IOException {
        int status = LocalApplication.run(new String[] {input(), "out.html", "2", "5"}, dir.resolve("none.properties"), err);
        assertEquals(1, status);
        assertTrue(err().contains("app.properties.example"), err());
    }

    @Test
    void outputFileMistakesFailBeforeTheSettingsAreLoaded() throws IOException {
        Path noSettings = dir.resolve("none.properties");
        String in = input();
        Path folder = Files.createDirectory(dir.resolve("samples"));
        String[][] cases = {
            {in, "missing-folder/out.html", "2", "5", "missing-folder"},
            {in, "", "2", "5", "outputFileName"},
            {in, dir.resolve(".").resolve("input.txt").toString(), "2", "5", "input.txt"},
            {in, folder.toString(), "2", "5", "samples"},
        };
        for (String[] c : cases) {
            errBytes.reset();
            int status = LocalApplication.run(new String[] {c[0], c[1], c[2], c[3]}, noSettings, err);
            assertEquals(1, status, c[1]);
            assertTrue(err().contains(c[4]), err());
            assertTrue(err().contains(LocalAppArguments.USAGE), err());
            assertTrue(!err().contains("Settings error"), err());
        }
    }

    @Test
    void validInputReturnsZero() throws IOException {
        assertEquals(0, LocalApplication.run(new String[] {input(), "out.html", "2", "5"}, settingsWithCap("9"), err));
        assertEquals("", err());
    }
}
