package dsp.ocr.localapp;

import dsp.ocr.common.SummaryLine;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * The one method the client calls after the done message (design D1, D3): reads and checks the whole summary first,
 * and only then writes the output file. So an unusable summary leaves no output and no temporary file.
 */
public final class HtmlOutput {
    private HtmlOutput() {
    }

    /** Throws {@link SummaryException} for an unusable summary, and {@link IOException} when writing fails. */
    public static void build(BufferedReader summary, TextReader texts, Path output) throws IOException {
        List<SummaryLine> lines = new SummaryReader().read(summary);
        OutputFile.write(output, out -> HtmlReport.write(lines, texts, out));
    }
}
