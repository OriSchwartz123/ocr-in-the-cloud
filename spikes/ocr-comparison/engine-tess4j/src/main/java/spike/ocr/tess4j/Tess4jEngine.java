package spike.ocr.tess4j;

import java.io.File;
import java.nio.file.Path;

import net.sourceforge.tess4j.Tesseract;
import spike.ocr.OcrEngine;

/**
 * Tess4J 5.20.0: the high-level Tesseract class.
 *
 * Note for the results: Tess4J's Tesseract.doOCR() creates and destroys the
 * native Tesseract engine inside every call. So most of the native start-up
 * cost appears in the recognition time of each image, not in init().
 */
public class Tess4jEngine implements OcrEngine {

    private final Path tessdata;
    private Tesseract tesseract;

    public Tess4jEngine(Path tessdata) {
        this.tessdata = tessdata;
    }

    @Override
    public String name() {
        return "Tess4J 5.20.0";
    }

    @Override
    public void init() {
        tesseract = new Tesseract();
        tesseract.setDatapath(tessdata.toString());
        tesseract.setLanguage("eng");
    }

    @Override
    public String recognize(File image) throws Exception {
        return tesseract.doOCR(image);
    }

    @Override
    public void close() {
        tesseract = null; // nothing to release: doOCR() already released the native engine
    }
}
