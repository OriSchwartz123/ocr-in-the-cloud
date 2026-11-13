package dsp.ocr.worker;

import static org.bytedeco.leptonica.global.leptonica.pixDestroy;
import static org.bytedeco.leptonica.global.leptonica.pixRead;
import static org.bytedeco.leptonica.global.leptonica.pixReadHeader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.leptonica.PIX;
import org.bytedeco.tesseract.TessBaseAPI;

/**
 * The OCR engine: Tesseract 5.5.3 through bytedeco (0010). The language data is loaded once, in the constructor, and
 * the engine is reused for every image.
 *
 * <p>Each instance owns its own {@code TessBaseAPI} and the class has no static mutable state, so several instances
 * can exist in one process (design D3). One instance must be used by one thread at a time.
 */
public final class TesseractEngine implements TextRecognizer, AutoCloseable {
    /** Above this many pixels an image is refused before it is decoded (0013). */
    static final long MAX_PIXELS = 25_000_000L;

    private TessBaseAPI api;
    private int initCalls;

    public TesseractEngine(Path tessdataFolder) {
        TessBaseAPI candidate = new TessBaseAPI();
        initCalls++;
        // Init returns 0 on success. The path is the folder that contains eng.traineddata.
        if (candidate.Init(tessdataFolder.toString(), "eng") != 0) {
            candidate.close();
            throw new IllegalStateException("cannot initialize the OCR engine: eng.traineddata is missing or unreadable in "
                    + tessdataFolder);
        }
        this.api = candidate;
    }

    /** How many times {@code TessBaseAPI.Init} was called by this instance: always 1 (a test checks it). */
    int initCalls() {
        return initCalls;
    }

    @Override
    public String recognize(Path image) throws ImageError {
        if (api == null) {
            throw new IllegalStateException("the OCR engine is closed");
        }
        try {
            if (Files.size(image) == 0) {
                throw ImageError.permanent("not an image");
            }
        } catch (IOException e) {
            throw new ImageError(new ImageOutcome.TransientError("cannot read the downloaded file: " + e.getMessage()), e);
        }
        String file = image.toAbsolutePath().toString();

        // Size check from the header only, before decoding (0013, design D3).
        // Overload used: pixReadHeader(String filename, int[] format, int[] w, int[] h, int[] bps, int[] spp, int[] iscmap),
        // checked against leptonica 1.87.0-1.5.14 with javap (task 1.2).
        int[] width = new int[1];
        int[] height = new int[1];
        if (pixReadHeader(file, new int[1], width, height, new int[1], new int[1], new int[1]) != 0) {
            throw ImageError.permanent("not an image");
        }
        if ((long) width[0] * height[0] > MAX_PIXELS) {
            throw ImageError.permanent("image too large: " + width[0] + "x" + height[0] + " pixels, limit 25 million");
        }

        // Leptonica recognizes the format by the content of the file, not by its name.
        PIX pix = pixRead(file);
        if (pix == null) {
            throw ImageError.permanent("not an image");
        }
        BytePointer text = null;
        try {
            api.SetImage(pix);
            text = api.GetUTF8Text();
            if (text == null) {
                throw ImageError.permanent("OCR failed");
            }
            return text.getString(StandardCharsets.UTF_8);
        } finally {
            // Native memory is not managed by the garbage collector.
            if (text != null) {
                text.deallocate();
            }
            pixDestroy(pix);
        }
    }

    /** Releases the native engine of this instance only. */
    @Override
    public void close() {
        if (api != null) {
            api.End();
            api.close();
            api = null;
        }
    }
}
