package dsp.ocr.localapp;

import dsp.ocr.common.MessageFormatException;
import dsp.ocr.common.SummaryLine;
import dsp.ocr.common.SummaryLineCodec;
import java.io.BufferedReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads and checks a whole summary file before anything is written (design D3, D4). A summary line is small, so the
 * list fits in memory even for a large task; the texts are not part of it.
 */
final class SummaryReader {
    private final SummaryLineCodec codec = new SummaryLineCodec();

    /** The lines in file order. Every problem is a {@link SummaryException} that names the line of the file. */
    List<SummaryLine> read(BufferedReader in) throws IOException {
        List<String> rows = new ArrayList<>();
        for (String row = in.readLine(); row != null; row = in.readLine()) {
            rows.add(row);
        }
        // One empty line at the end (after the final line break) is not an error; any other empty line is.
        if (!rows.isEmpty() && rows.get(rows.size() - 1).isEmpty()) {
            rows.remove(rows.size() - 1);
        }
        List<SummaryLine> lines = new ArrayList<>(rows.size());
        int previousNumber = 0;
        for (int i = 0; i < rows.size(); i++) {
            int fileLine = i + 1;
            if (rows.get(i).isEmpty()) {
                throw new SummaryException("summary file line " + fileLine + ": the line is empty");
            }
            SummaryLine line;
            try {
                line = codec.decode(rows.get(i));
            } catch (MessageFormatException e) {
                throw new SummaryException("summary file line " + fileLine + ": " + e.getMessage(), e);
            }
            requireWritable(fileLine, "link", line.link());
            if (!line.success()) {
                requireWritable(fileLine, "error description", line.errorDescription());
            }
            if (line.lineNumber() <= previousNumber) {
                throw new SummaryException("summary file line " + fileLine + ": line number " + line.lineNumber()
                        + " is not greater than the line number " + previousNumber + " before it");
            }
            previousNumber = line.lineNumber();
            lines.add(line);
        }
        return lines;
    }

    /**
     * The output file is written in UTF-8, and its writer refuses a string with an unpaired surrogate. Testing it here
     * finds the problem before anything is written, as a broken summary, with the line of the file. canEncode is the
     * same test the writer applies, and a valid pair is accepted (design D2).
     */
    private static void requireWritable(int fileLine, String field, String text) {
        // A new encoder each time: an encoder is not thread-safe.
        if (!Html.CHARSET.newEncoder().canEncode(text)) {
            throw new SummaryException("summary file line " + fileLine + ": the " + field
                    + " cannot be written as " + Html.CHARSET.name() + " (an unpaired surrogate)");
        }
    }
}
