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
            if (line.lineNumber() <= previousNumber) {
                throw new SummaryException("summary file line " + fileLine + ": line number " + line.lineNumber()
                        + " is not greater than the line number " + previousNumber + " before it");
            }
            previousNumber = line.lineNumber();
            lines.add(line);
        }
        return lines;
    }
}
