package spike.ocr.javaocr;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;

import javax.imageio.ImageIO;

import net.sourceforge.javaocr.ocrPlugins.mseOCR.OCRScanner;
import spike.ocr.OcrEngine;

/**
 * javaOCR 1.0 (mseOCR OCRScanner).
 *
 * Finding: OCRScanner recognizes a character only by comparing it with
 * training images of that character, which must be loaded first through
 * TrainingImageLoader and addTrainingImages(). The library ships no trained
 * data. Training images for the fonts in our input are not something we can
 * easily provide, so per the spike's rules this is not worked around:
 * init() fails with that explanation, and the runner records it as the result.
 * Details: docs/experiments/ocr-comparison.md
 */
public class JavaOcrEngine implements OcrEngine {

    private OCRScanner scanner;

    @Override
    public String name() {
        return "javaOCR 1.0";
    }

    @Override
    public void init() {
        scanner = new OCRScanner();
        // No call to scanner.addTrainingImages(...): we have no training images.
        throw new IllegalStateException(
                "javaOCR needs training images for every character (TrainingImageLoader + addTrainingImages); "
                        + "it ships no trained data, and none are provided in this spike");
    }

    @Override
    public String recognize(File image) throws Exception {
        BufferedImage img = ImageIO.read(image);
        if (img == null) {
            throw new IOException("ImageIO could not read the image");
        }
        // 0,0,0,0 = the whole image; null = all character ranges that were trained.
        return scanner.scan(img, 0, 0, 0, 0, null);
    }

    @Override
    public void close() {
        scanner = null;
    }
}
