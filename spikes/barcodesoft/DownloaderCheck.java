import dsp.ocr.worker.ImageDownloader;
import dsp.ocr.worker.ImageOutcome;
import dsp.ocr.worker.ImageProcessor;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The worker's real downloader (the class in dist/worker.jar, after the fix of task 9.1) against the real links: 10 GETs of
 * each, and what outcome each one gives. The OCR is never reached for a 404, so a recognizer that does nothing is enough.
 * Run: {@code java -cp dist/worker.jar spikes/barcodesoft/DownloaderCheck.java}
 */
public class DownloaderCheck {
    public static void main(String[] args) {
        List<String> links = List.of("http://www.barcodesoft.com/barcode-image/ocrbrep.png",
                "http://www.barcodesoft.com/barcode-image/ocramapping.jpg",
                "http://www.idautomation.com/ocr-a-and-ocr-b-fonts/new_sizes_ocr.png");
        for (String link : links) {
            Map<String, Integer> outcomes = new TreeMap<>();
            ImageProcessor processor = new ImageProcessor(new ImageDownloader(), image -> "unused");
            for (int run = 1; run <= 10; run++) {
                ImageOutcome outcome = processor.process(link);
                outcomes.merge(outcome.toString(), 1, Integer::sum);
            }
            System.out.println(link.substring(link.lastIndexOf('/') + 1) + " | 10 runs | " + outcomes);
        }
    }
}
