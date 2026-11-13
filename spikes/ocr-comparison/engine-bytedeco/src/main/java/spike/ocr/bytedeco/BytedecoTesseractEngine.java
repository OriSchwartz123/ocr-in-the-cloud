package spike.ocr.bytedeco;

import static org.bytedeco.leptonica.global.leptonica.pixDestroy;
import static org.bytedeco.leptonica.global.leptonica.pixRead;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.leptonica.PIX;
import org.bytedeco.tesseract.TessBaseAPI;

import spike.ocr.OcrEngine;

/**
 * Tesseract 5.5.3 through bytedeco javacpp-presets 1.5.14: the C++ API
 * (TessBaseAPI) called directly from Java.
 *
 * The native engine is created once in init() and reused for every image.
 * Native memory (the PIX image, the returned text) is not managed by the
 * garbage collector, so it is released explicitly.
 */
public class BytedecoTesseractEngine implements OcrEngine {

    private final Path tessdata;
    private TessBaseAPI api;

    public BytedecoTesseractEngine(Path tessdata) {
        this.tessdata = tessdata;
    }

    @Override
    public String name() {
        return "bytedeco tesseract 5.5.3-1.5.14";
    }

    @Override
    public void init() {
        api = new TessBaseAPI();
        // Init returns 0 on success. The path is the tessdata folder itself.
        if (api.Init(tessdata.toString(), "eng") != 0) {
            throw new IllegalStateException("TessBaseAPI.Init failed (is eng.traineddata in " + tessdata + "?)");
        }
    }

    @Override
    public String recognize(File image) throws Exception {
        // Leptonica reads the image file (the same library Tesseract itself uses).
        PIX pix = pixRead(image.getAbsolutePath());
        if (pix == null) {
            throw new IOException("Leptonica could not read the image");
        }
        BytePointer text = null;
        try {
            api.SetImage(pix);
            text = api.GetUTF8Text();
            return text == null ? "" : text.getString(StandardCharsets.UTF_8);
        } finally {
            if (text != null) {
                text.deallocate();
            }
            pixDestroy(pix);
        }
    }

    @Override
    public void close() {
        if (api != null) {
            api.End();
            api.close();
            api = null;
        }
    }
}
