package dsp.ocr.common;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The one rule of the lines of an input file (0023), used by the manager to split a task and by the client to reject a
 * file with no links, so that the two can never disagree. It works on bytes: the byte of a line break never appears
 * inside a UTF-8 character of more than one byte, so the split comes before the decoding, and one invalid byte spoils
 * only its own line.
 */
public final class InputFile {
    /** The description of an error line for a line that is not valid UTF-8 (0023). */
    public static final String INVALID_UTF8 = "the line is not valid UTF-8";

    private static final byte LINE_FEED = 0x0A;
    private static final byte CARRIAGE_RETURN = 0x0D;

    private InputFile() {
    }

    /**
     * A line of the input file that is not blank: its number in the file, counted from 1, and its text. A valid line is
     * a link; a line with invalid bytes ({@code valid} false) has each invalid byte written as {@code \xNN} in its
     * "link", and gets an error line from the manager instead of an image task.
     */
    public record Line(int lineNumber, String link, boolean valid) {
    }

    /**
     * The lines of the file that are not blank, in order, with the numbers they have in the file. A line break ends a
     * line and does not start one, so the empty text after the last line break is no line; a {@code \r} before a line
     * break is removed; a line that is empty, or only spaces and tabs, is blank and is left out, and the lines after it
     * keep their numbers; spaces and tabs at both ends of a link are removed and nothing inside it is changed; a UTF-8
     * byte order mark at the start of the file is removed.
     */
    public static List<Line> parse(byte[] bytes) {
        List<Line> lines = new ArrayList<>();
        int start = hasByteOrderMark(bytes) ? 3 : 0;
        int number = 1;
        while (start < bytes.length) {
            int end = start;
            while (end < bytes.length && bytes[end] != LINE_FEED) {
                end++;
            }
            int contentEnd = end;
            if (contentEnd > start && bytes[contentEnd - 1] == CARRIAGE_RETURN) {
                contentEnd--;
            }
            addLine(lines, number, bytes, start, contentEnd);
            number++;
            start = end + 1; // skips the line feed; past the end when the file has no final line break
        }
        return lines;
    }

    private static boolean hasByteOrderMark(byte[] bytes) {
        return bytes.length >= 3 && bytes[0] == (byte) 0xEF && bytes[1] == (byte) 0xBB && bytes[2] == (byte) 0xBF;
    }

    private static void addLine(List<Line> lines, int number, byte[] bytes, int from, int to) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer in = ByteBuffer.wrap(bytes, from, to - from);
        CharBuffer out = CharBuffer.allocate(Math.max(1, to - from));
        StringBuilder text = new StringBuilder();
        boolean valid = true;
        while (true) {
            CoderResult result = decoder.decode(in, out, true);
            if (result.isUnderflow()) {
                result = decoder.flush(out);
            }
            out.flip();
            text.append(out);
            out.clear();
            if (result.isUnderflow()) {
                break;
            }
            if (result.isError()) {
                valid = false;
                for (int i = 0; i < result.length(); i++) {
                    text.append(String.format("\\x%02X", in.get() & 0xFF));
                }
            }
            // An overflow of the output buffer only continues the loop: the output was emptied above.
        }
        String link = trimSpacesAndTabs(text.toString());
        if (!link.isEmpty()) {
            lines.add(new Line(number, link, valid));
        }
    }

    private static String trimSpacesAndTabs(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isSpaceOrTab(text.charAt(start))) {
            start++;
        }
        while (end > start && isSpaceOrTab(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    private static boolean isSpaceOrTab(char c) {
        return c == ' ' || c == '\t';
    }
}
