package dsp.ocr.localapp;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/** The two text functions of the HTML output (design D1, D2). */
final class Html {
    /** The charset of the output file and of the {@code <meta>} declaration: one constant, so they cannot disagree. */
    static final Charset CHARSET = StandardCharsets.UTF_8;

    private Html() {
    }

    /**
     * Makes a text safe inside an element and inside a double-quoted (or single-quoted) attribute value.
     * {@code &} goes first, so that the entities added after it are not escaped again.
     */
    static String escape(String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    /**
     * Removes the line breaks at the end of the text (0018), then turns each other {@code \r\n}, {@code \r} and
     * {@code \n} into {@code <br>}. Spaces are kept. Meant for a text that is already escaped.
     */
    static String lineBreaks(String text) {
        int end = text.length();
        while (end > 0 && (text.charAt(end - 1) == '\n' || text.charAt(end - 1) == '\r')) {
            end--;
        }
        // \r\n first, so that it is one break and not two.
        return text.substring(0, end).replace("\r\n", "<br>").replace("\r", "<br>").replace("\n", "<br>");
    }
}
