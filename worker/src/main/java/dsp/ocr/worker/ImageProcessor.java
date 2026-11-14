package dsp.ocr.worker;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Processes one image from a link: download, OCR, and always exactly one {@link ImageOutcome} (design D1).
 * {@link #process} never throws, so the worker loop can turn the outcome into a result, a deletion or a release
 * without knowing anything about HTTP or Tesseract.
 */
public final class ImageProcessor {
    private static final Logger LOG = LoggerFactory.getLogger(ImageProcessor.class);

    private final ImageDownloader downloader;
    private final TextRecognizer recognizer;
    private final WorkerLog log;
    private volatile ImageTimes lastTimes = ImageTimes.UNKNOWN;

    public ImageProcessor(ImageDownloader downloader, TextRecognizer recognizer) {
        this(downloader, recognizer, WorkerLog.of(LOG));
    }

    ImageProcessor(ImageDownloader downloader, TextRecognizer recognizer, WorkerLog log) {
        this.downloader = downloader;
        this.recognizer = recognizer;
        this.log = log;
    }

    /**
     * The times of the last call of {@link #process} on this object. One processor belongs to one processing thread
     * (the worker makes one for each), so the value is read by the thread that wrote it, right after the call.
     */
    ImageTimes lastTimes() {
        return lastTimes;
    }

    public ImageOutcome process(String link) {
        Path file = null;
        ImageOutcome outcome;
        long start = System.nanoTime();
        long downloadMillis = ImageTimes.NOT_RUN;
        long ocrMillis = ImageTimes.NOT_RUN;
        try {
            try {
                file = downloader.download(link);
            } finally {
                downloadMillis = millisSince(start);
            }
            long ocrStart = System.nanoTime();
            try {
                outcome = new ImageOutcome.Success(recognizer.recognize(file));
            } finally {
                ocrMillis = millisSince(ocrStart);
            }
        } catch (ImageError e) {
            outcome = e.outcome();
        } catch (OutOfMemoryError e) {
            // Caught so the worker survives and the next image is processed normally (0007). Transient: a smaller
            // load later, or another worker, may succeed.
            outcome = new ImageOutcome.TransientError("out of memory");
        } catch (Throwable e) {
            if (!ErrorClassifier.isRecognized(e)) {
                // An unknown exception is transient by 0007, and may be a bug: its stack trace is the only clue (worker-loop, P3).
                log.error("unexpected exception while processing " + link, e);
            }
            outcome = ErrorClassifier.classifyException(e);
        } finally {
            deleteQuietly(file);
            lastTimes = new ImageTimes(downloadMillis, ocrMillis);
        }
        if (!(outcome instanceof ImageOutcome.Success)) {
            log.warn("image " + link + " ended with " + outcome);
        }
        return outcome;
    }

    private static long millisSince(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    private static void deleteQuietly(Path file) {
        if (file == null) {
            return;
        }
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            LOG.warn("cannot delete the temporary file {}: {}", file, e.getMessage());
        }
    }
}
