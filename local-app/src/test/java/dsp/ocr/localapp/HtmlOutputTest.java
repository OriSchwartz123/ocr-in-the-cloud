package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.S3Location;
import dsp.ocr.common.SummaryLine;
import dsp.ocr.common.SummaryLineCodec;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HtmlOutputTest {
    @TempDir
    Path dir;

    private static BufferedReader reader(String content) {
        return new BufferedReader(new StringReader(content));
    }

    private List<String> filesInDir() throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void invalidSummaryWritesNothing() throws IOException {
        Path out = dir.resolve("out.html");
        assertThrows(SummaryException.class, () -> HtmlOutput.build(reader("not json\n"), loc -> java.util.Optional.empty(), out));
        assertEquals(List.of(), filesInDir());
    }

    @Test
    void invalidSummaryLeavesAnExistingOutputUnchanged() throws IOException {
        Path out = dir.resolve("out.html");
        Files.writeString(out, "old");
        assertThrows(SummaryException.class, () -> HtmlOutput.build(reader("not json\n"), loc -> java.util.Optional.empty(), out));
        assertEquals("old", Files.readString(out));
        assertEquals(List.of("out.html"), filesInDir());
    }

    @Test
    void validSummaryWritesTheHtml() throws IOException {
        Path out = dir.resolve("out.html");
        String line = new SummaryLineCodec().encode(SummaryLine.success(1, "http://x/1", new S3Location("b", "k")));
        HtmlOutput.build(reader(line + "\n"), loc -> java.util.Optional.of("hello"), out);
        assertTrue(Files.readString(out, StandardCharsets.UTF_8).contains("<p><img src=\"http://x/1\"><br>hello</p>"));
        assertEquals(List.of("out.html"), filesInDir());
    }

    /** The whole path with the 24 links of samples/input-example.txt (design D8). */
    @Test
    void endToEndWithTheSampleLinks() throws IOException {
        Path samples = Path.of("..", "samples", "input-example.txt");
        List<String> links = Files.readAllLines(samples).stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
        assertEquals(24, links.size());

        Path texts = Files.createDirectories(dir.resolve("texts"));
        Path bucket = Files.createDirectories(texts.resolve("b"));
        SummaryLineCodec codec = new SummaryLineCodec();
        List<String> summary = new ArrayList<>();
        for (int i = 0; i < links.size(); i++) {
            int n = i + 1;
            if (n % 4 == 0) {
                summary.add(codec.encode(SummaryLine.error(n, links.get(i), "HTTP 404")));
                continue;
            }
            summary.add(codec.encode(SummaryLine.success(n, links.get(i), new S3Location("b", "t" + n))));
            if (n == 5) {
                continue; // the text of line 5 is missing
            }
            byte[] bytes = n == 6 ? new byte[] {'x', (byte) 0xFF} : ("text " + n + "\n").getBytes(StandardCharsets.UTF_8);
            Files.write(bucket.resolve("t" + n), bytes);
        }
        Path out = dir.resolve("out.html");
        HtmlOutput.build(reader(String.join("\n", summary) + "\n"), new LocalFolderTextReader(texts), out);

        List<String> entries = Files.readAllLines(out).stream().filter(s -> s.startsWith("<p>")).toList();
        assertEquals(24, entries.size());
        for (int i = 0; i < 24; i++) {
            int n = i + 1;
            String link = links.get(i);
            String expected;
            if (n % 4 == 0) {
                expected = "<p>" + Html.escape(link) + " HTTP 404</p>";
            } else if (n == 5) {
                expected = "<p>" + Html.escape(link) + " text missing</p>";
            } else if (n == 6) {
                expected = "<p>" + Html.escape(link) + " text unreadable</p>";
            } else {
                expected = "<p><img src=\"" + Html.escape(link) + "\"><br>text " + n + "</p>";
            }
            assertEquals(expected, entries.get(i), "entry " + n);
        }
        // For the one look in a browser (task 9.1): -Docr.keepOutput=<path> copies the file there.
        String keep = System.getProperty("ocr.keepOutput");
        if (keep != null) {
            Files.copy(out, Path.of(keep), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Test
    void summaryWithANullLineWritesNothingAndKeepsAnExistingOutput() throws IOException {
        Path out = dir.resolve("out.html");
        Files.writeString(out, "old");
        String line = new SummaryLineCodec().encode(SummaryLine.error(1, "http://x/1", "HTTP 404"));
        SummaryException e = assertThrows(SummaryException.class,
                () -> HtmlOutput.build(reader(line + "\nnull\n"), loc -> java.util.Optional.empty(), out));
        assertTrue(e.getMessage().startsWith("summary file line 2: "), e.getMessage());
        assertEquals("old", Files.readString(out));
        assertEquals(List.of("out.html"), filesInDir());
    }

    @Test
    void summaryWithAnUnwritableLinkWritesNothingAndKeepsAnExistingOutput() throws IOException {
        Path out = dir.resolve("out.html");
        Files.writeString(out, "old");
        String line1 = new SummaryLineCodec().encode(SummaryLine.error(1, "http://x/1", "HTTP 404"));
        String line2 = "{\"lineNumber\":2,\"link\":\"http://x/\\ud800\",\"success\":false,\"errorDescription\":\"e\"}";
        SummaryException e = assertThrows(SummaryException.class,
                () -> HtmlOutput.build(reader(line1 + "\n" + line2 + "\n"), loc -> java.util.Optional.empty(), out));
        assertTrue(e.getMessage().startsWith("summary file line 2: "), e.getMessage());
        assertEquals("old", Files.readString(out));
        assertEquals(List.of("out.html"), filesInDir());
    }

    @Test
    void summaryWithAnUnwritableLinkCreatesNoOutputAndNoTemporaryFile() throws IOException {
        Path out = dir.resolve("out.html");
        String line = "{\"lineNumber\":1,\"link\":\"http://x/\\ud800\",\"success\":false,\"errorDescription\":\"e\"}";
        assertThrows(SummaryException.class,
                () -> HtmlOutput.build(reader(line + "\n"), loc -> java.util.Optional.empty(), out));
        assertEquals(List.of(), filesInDir());
    }
}
