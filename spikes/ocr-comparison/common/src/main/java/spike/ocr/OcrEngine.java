package spike.ocr;

import java.io.File;

/**
 * One OCR library behind a common interface, so the runner can measure all
 * libraries the same way.
 *
 * Life cycle: init() once, recognize() once per image, close() at the end.
 * init() is separate from the constructor so the runner can time it on its own.
 */
public interface OcrEngine extends AutoCloseable {

    /** Short name for the results table, including the library version. */
    String name();

    /** Prepares the engine (loads native libraries, language data). Called once. */
    void init() throws Exception;

    /** Returns the text in the image, or throws if recognition failed. */
    String recognize(File image) throws Exception;

    /** Releases the engine's resources (including native memory). */
    @Override
    void close();
}
