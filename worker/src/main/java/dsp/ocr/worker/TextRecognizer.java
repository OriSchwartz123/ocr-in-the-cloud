package dsp.ocr.worker;

import java.nio.file.Path;

/** Recognizes the text of an image file. An interface so that tests can use a fake (design D1). */
public interface TextRecognizer {
    /**
     * Returns the text of the image, possibly empty.
     *
     * @throws ImageError when the image can never be processed (not an image, too large, no OCR result)
     */
    String recognize(Path image) throws ImageError;
}
