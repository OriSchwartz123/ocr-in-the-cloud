package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.S3Location;
import dsp.ocr.common.SummaryLine;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HtmlReportTest {
    private static final String HEAD = "<!DOCTYPE html>\n"
            + "<html><head><meta charset=\"utf-8\"><title>OCR</title></head><body>\n";
    private static final String END = "</body></html>\n";

    /** A text reader over a map: a key with no entry is missing, a key mapped to null is unreadable. */
    private static final class FakeTexts implements TextReader {
        final Map<String, String> texts = new HashMap<>();
        final List<String> reads = new ArrayList<>();

        FakeTexts put(String key, String text) {
            texts.put(key, text);
            return this;
        }

        @Override
        public Optional<String> read(S3Location location) throws IOException {
            reads.add(location.key());
            if (!texts.containsKey(location.key())) {
                return Optional.empty();
            }
            String text = texts.get(location.key());
            if (text == null) {
                throw new IOException("cannot read " + location);
            }
            return Optional.of(text);
        }
    }

    private static SummaryLine ok(int n, String link) {
        return SummaryLine.success(n, link, new S3Location("b", "k" + n));
    }

    private static String html(List<SummaryLine> lines, TextReader texts) throws IOException {
        StringWriter out = new StringWriter();
        HtmlReport.write(lines, texts, out);
        return out.toString();
    }

    @Test
    void theExactHtmlOfFourLines() throws IOException {
        FakeTexts texts = new FakeTexts().put("k1", "3D Text\n").put("k4", null);
        String html = html(List.of(
                ok(1, "http://example.com/a.png"),
                SummaryLine.error(2, "http://example.com/missing.png", "HTTP 404"),
                ok(3, "http://example.com/c.png"),
                ok(4, "http://example.com/d.png")), texts);
        assertEquals(HEAD
                + "<p><img src=\"http://example.com/a.png\"><br>3D Text</p>\n"
                + "<p>http://example.com/missing.png HTTP 404</p>\n"
                + "<p>http://example.com/c.png text missing</p>\n"
                + "<p>http://example.com/d.png text unreadable</p>\n"
                + END, html);
    }

    @Test
    void headAndClosedParagraphs() throws IOException {
        FakeTexts texts = new FakeTexts().put("k1", "a").put("k2", "b");
        String html = html(List.of(ok(1, "http://x/1"), ok(2, "http://x/2")), texts);
        assertTrue(html.startsWith("<!DOCTYPE html>"));
        assertTrue(html.contains("<meta charset=\"utf-8\">") && html.contains("<title>OCR</title>"));
        assertEquals(2, html.split("<p>", -1).length - 1);
        assertEquals(2, html.split("</p>", -1).length - 1);
    }

    @Test
    void charactersOutsideWindows1252AreUnchanged() throws IOException {
        FakeTexts texts = new FakeTexts().put("k1", "שלום €");
        assertTrue(html(List.of(ok(1, "http://x/1")), texts).contains("<br>שלום €</p>"));
    }

    @Test
    void threeLinesInOrder() throws IOException {
        FakeTexts texts = new FakeTexts().put("k1", "one").put("k2", "two").put("k3", "three");
        String html = html(List.of(ok(1, "http://x/1"), ok(2, "http://x/2"), ok(3, "http://x/3")), texts);
        assertTrue(html.indexOf("one") < html.indexOf("two") && html.indexOf("two") < html.indexOf("three"));
    }

    @Test
    void theSameLinkTwiceGivesTwoEntriesWithTheirOwnTexts() throws IOException {
        FakeTexts texts = new FakeTexts().put("k1", "first").put("k2", "second");
        String html = html(List.of(ok(1, "http://x/same"), ok(2, "http://x/same")), texts);
        assertTrue(html.contains("<p><img src=\"http://x/same\"><br>first</p>\n<p><img src=\"http://x/same\"><br>second</p>"));
    }

    @Test
    void emptyTextIsAnImageWithNoTextAndNotAnError() throws IOException {
        String html = html(List.of(ok(1, "http://x/1")), new FakeTexts().put("k1", ""));
        assertEquals(HEAD + "<p><img src=\"http://x/1\"><br></p>\n" + END, html);
    }

    @Test
    void failedLineHasNoImage() throws IOException {
        String html = html(List.of(SummaryLine.error(1, "http://x/m.png", "HTTP 404")), new FakeTexts());
        assertTrue(html.contains("<p>http://x/m.png HTTP 404</p>"));
        assertFalse(html.contains("<img"));
    }

    @Test
    void missingTextOfLine2KeepsTheOtherLines() throws IOException {
        FakeTexts texts = new FakeTexts().put("k1", "one").put("k3", "three");
        String html = html(List.of(ok(1, "http://x/1"), ok(2, "http://x/2"), ok(3, "http://x/3")), texts);
        assertTrue(html.contains("<p><img src=\"http://x/1\"><br>one</p>"));
        assertTrue(html.contains("<p>http://x/2 text missing</p>"));
        assertTrue(html.contains("<p><img src=\"http://x/3\"><br>three</p>"));
    }

    @Test
    void missingAndUnreadableAreToldApart() throws IOException {
        FakeTexts texts = new FakeTexts().put("k2", null);
        String html = html(List.of(ok(1, "http://x/1"), ok(2, "http://x/2")), texts);
        assertTrue(html.contains("<p>http://x/1 text missing</p>"));
        assertTrue(html.contains("<p>http://x/2 text unreadable</p>"));
    }

    @Test
    void invalidUtf8ThroughTheFolderReaderIsUnreadableAndNeverReplaced(@TempDir Path root) throws IOException {
        Files.createDirectories(root.resolve("b"));
        Files.writeString(root.resolve("b").resolve("k1"), "fine", StandardCharsets.UTF_8);
        Files.write(root.resolve("b").resolve("k2"), new byte[] {'a', (byte) 0xFF, 'b'});
        Files.writeString(root.resolve("b").resolve("k3"), "also fine", StandardCharsets.UTF_8);
        String html = html(List.of(ok(1, "http://x/1"), ok(2, "http://x/2"), ok(3, "http://x/3")),
                new LocalFolderTextReader(root));
        assertTrue(html.contains("<p>http://x/2 text unreadable</p>"));
        assertFalse(html.contains("�"));
        assertTrue(html.contains("fine</p>") && html.contains("also fine</p>"));
    }

    @Test
    void lineBreaksAtTheEndGiveNoBr() throws IOException {
        String html = html(List.of(ok(1, "http://x/1")), new FakeTexts().put("k1", "3D Text\r\n\r\n"));
        assertTrue(html.contains("<br>3D Text</p>"), html);
    }

    @Test
    void aTextOfLineBreaksOnlyIsAnEmptyText() throws IOException {
        String html = html(List.of(ok(1, "http://x/1")), new FakeTexts().put("k1", "\n\n"));
        assertTrue(html.contains("<p><img src=\"http://x/1\"><br></p>"));
    }

    @Test
    void aTextOfTwoLinesHasOneBr() throws IOException {
        String html = html(List.of(ok(1, "http://x/1")), new FakeTexts().put("k1", "first\r\nsecond"));
        assertTrue(html.contains("<br>first<br>second</p>"));
    }

    @Test
    void ocrTextWithHtmlCharactersIsEscaped() throws IOException {
        String html = html(List.of(ok(1, "http://x/1")), new FakeTexts().put("k1", "<b>a & \"b\"</b>"));
        assertTrue(html.contains("&lt;b&gt;a &amp; &quot;b&quot;&lt;/b&gt;"));
        assertFalse(html.contains("<b>") || html.contains("</b>"));
    }

    @Test
    void aLinkWithAQuoteCannotEndTheAttribute() throws IOException {
        String link = "http://example.com/a.png?x=\"><script>";
        String html = html(List.of(ok(1, link), SummaryLine.error(2, link, "HTTP 404")), new FakeTexts().put("k1", "t"));
        assertTrue(html.contains("<img src=\"http://example.com/a.png?x=&quot;&gt;&lt;script&gt;\">"));
        assertFalse(html.contains("<script"));
    }

    @Test
    void descriptionWithHtmlCharactersIsEscaped() throws IOException {
        String html = html(List.of(SummaryLine.error(1, "http://x/1", "a < b & c")), new FakeTexts());
        assertTrue(html.contains("<p>http://x/1 a &lt; b &amp; c</p>"));
    }

    @Test
    void eachTextIsReadOnceInOrderAndOnlyAfterThePreviousEntryIsWritten() throws IOException {
        StringWriter out = new StringWriter();
        List<String> seenWhenRead = new ArrayList<>();
        List<String> reads = new ArrayList<>();
        TextReader counting = location -> {
            reads.add(location.key());
            seenWhenRead.add(out.toString());
            return Optional.of("text of " + location.key());
        };
        HtmlReport.write(List.of(ok(1, "http://x/1"), ok(2, "http://x/2"), ok(3, "http://x/3")), counting, out);
        assertEquals(List.of("k1", "k2", "k3"), reads);
        assertFalse(seenWhenRead.get(0).contains("text of k1"));
        assertTrue(seenWhenRead.get(1).contains("<p><img src=\"http://x/1\"><br>text of k1</p>\n"));
        assertFalse(seenWhenRead.get(1).contains("http://x/2"));
    }

    @Test
    void aFailedLineIsNotReadFromTheTextReader() throws IOException {
        FakeTexts texts = new FakeTexts();
        html(List.of(SummaryLine.error(1, "http://x/1", "HTTP 404")), texts);
        assertEquals(List.of(), texts.reads);
    }
}
