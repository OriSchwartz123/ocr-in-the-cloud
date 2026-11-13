package dsp.ocr.worker;

import dsp.ocr.common.SettingsException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Entry point of a worker. Its settings come from its command-line arguments, never from a file (design D7). */
public final class Worker {
    private static final Logger LOG = LoggerFactory.getLogger(Worker.class);

    private Worker() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.err));
    }

    /** Returns the exit status: 0 on success, 1 on a settings or OCR initialization error. Tests call this directly. */
    static int run(String[] args, PrintStream err) {
        WorkerArguments arguments;
        try {
            arguments = WorkerArguments.parse(args);
        } catch (SettingsException e) {
            err.println("Settings error: " + e.getMessage());
            return 1;
        }
        LOG.info("settings: {}, ocr.tessdata: {}", arguments.settings(), arguments.tessdata());

        Path data = arguments.tessdata().resolve("eng.traineddata");
        if (!Files.isRegularFile(data)) {
            err.println("OCR error: eng.traineddata not found in the folder " + arguments.tessdata() + " (ocr.tessdata)");
            return 1;
        }
        // The engine is created once at startup, so a broken installation fails here and not on every image.
        // The loop that uses it is added in worker-loop.
        try (TesseractEngine engine = new TesseractEngine(arguments.tessdata())) {
            LOG.info("OCR engine initialized ({} Init call)", engine.initCalls());
        } catch (RuntimeException | LinkageError e) {
            err.println("OCR error: " + e.getMessage());
            return 1;
        }
        return 0;
    }
}
