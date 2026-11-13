package dsp.ocr.localapp;

import dsp.ocr.common.SummaryLine;
import java.io.IOException;
import java.io.Writer;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes the HTML document (design D6, 0018): one {@code <p>} per summary line, in order. Streams: one text is in
 * memory at a time. The line separator is {@code \n} on every platform, so that tests can compare strings.
 */
final class HtmlReport {
    private static final Logger LOG = LoggerFactory.getLogger(HtmlReport.class);

    static final String TEXT_MISSING = "text missing";
    static final String TEXT_UNREADABLE = "text unreadable";

    private HtmlReport() {
    }

    /** An {@link IOException} thrown here is a failure of {@code out}; a failure of {@code texts} becomes an entry. */
    static void write(List<SummaryLine> lines, TextReader texts, Writer out) throws IOException {
        out.write("<!DOCTYPE html>\n");
        out.write("<html><head><meta charset=\"" + Html.CHARSET.name().toLowerCase(Locale.ROOT)
                + "\"><title>OCR</title></head><body>\n");
        for (SummaryLine line : lines) {
            out.write(entry(line, texts));
            out.write("\n");
        }
        out.write("</body></html>\n");
    }

    private static String entry(SummaryLine line, TextReader texts) {
        if (!line.success()) {
            return failedEntry(line.link(), line.errorDescription());
        }
        Optional<String> text;
        try {
            text = texts.read(line.textLocation());
        } catch (IOException e) {
            LOG.warn("line {}: cannot read the text at {}", line.lineNumber(), line.textLocation(), e);
            return failedEntry(line.link(), TEXT_UNREADABLE);
        }
        if (text.isEmpty()) {
            LOG.warn("line {}: no text at {}", line.lineNumber(), line.textLocation());
            return failedEntry(line.link(), TEXT_MISSING);
        }
        return "<p><img src=\"" + Html.escape(line.link()) + "\"><br>"
                + Html.lineBreaks(Html.escape(text.get())) + "</p>";
    }

    private static String failedEntry(String link, String description) {
        return "<p>" + Html.escape(link) + " " + Html.escape(description) + "</p>";
    }
}
