package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ImageProcessorTest {
    private static TestServer server;

    @TempDir
    Path temp;

    @BeforeAll
    static void start() throws IOException {
        server = new TestServer(TestImages.text("HELLO"));
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    private ImageDownloader downloader() {
        return new ImageDownloader(Duration.ofSeconds(5), Duration.ofSeconds(10), ImageDownloader.DEFAULT_MAX_BYTES, temp);
    }

    private void assertTempEmpty() throws IOException {
        try (var files = Files.list(temp)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void recognizerThatFailsGivesPermanentOcrFailed() throws IOException {
        ImageProcessor p = new ImageProcessor(downloader(), image -> {
            throw ImageError.permanent("OCR failed");
        });
        assertEquals(new ImageOutcome.PermanentError("OCR failed"), p.process(server.url("/image.png")));
        assertTempEmpty();
    }

    @Test
    void outOfMemoryIsTransientAndTheNextImageSucceeds() throws IOException {
        boolean[] first = {true};
        ImageProcessor p = new ImageProcessor(downloader(), image -> {
            if (first[0]) {
                first[0] = false;
                throw new OutOfMemoryError("test");
            }
            return "text";
        });
        assertInstanceOf(ImageOutcome.TransientError.class, p.process(server.url("/image.png")));
        assertEquals(new ImageOutcome.Success("text"), p.process(server.url("/image.png")));
        assertTempEmpty();
    }

    @Test
    void unexpectedExceptionIsTransient() throws IOException {
        ImageProcessor p = new ImageProcessor(downloader(), image -> {
            throw new IllegalStateException("unknown");
        });
        assertInstanceOf(ImageOutcome.TransientError.class, p.process(server.url("/image.png")));
        assertTempEmpty();
    }

    @Test
    void anUnknownExceptionIsLoggedWithItsStackTrace() {
        RecordingLog log = new RecordingLog();
        IllegalStateException bug = new IllegalStateException("unknown");
        ImageProcessor p = new ImageProcessor(downloader(), image -> {
            throw bug;
        }, log);

        assertInstanceOf(ImageOutcome.TransientError.class, p.process(server.url("/image.png")));

        assertEquals(java.util.List.of(bug), log.causes);
        assertTrue(log.errors.get(0).contains("/image.png"), log.errors.toString());
    }

    @Test
    void recognizedErrorsAreLoggedWithoutAStackTrace() throws IOException {
        RecordingLog log = new RecordingLog();
        ImageProcessor permanent = new ImageProcessor(downloader(), image -> {
            throw ImageError.permanent("OCR failed");
        }, log);
        ImageProcessor network = new ImageProcessor(downloader(), image -> {
            throw new java.io.UncheckedIOException(new IOException("Connection reset"));
        }, log);
        ImageProcessor memory = new ImageProcessor(downloader(), image -> {
            throw new OutOfMemoryError("test");
        }, log);

        permanent.process(server.url("/image.png"));
        network.process(server.url("/image.png"));
        memory.process(server.url("/image.png"));
        new ImageProcessor(downloader(), image -> "x", log).process(server.url("/status/503"));
        new ImageProcessor(downloader(), image -> "x", log).process(server.url("/status/404"));

        assertEquals(java.util.List.of(), log.causes);
        assertEquals(java.util.List.of(), log.errors);
    }

    @Test
    void processNeverThrowsEvenOnANullLink() {
        ImageProcessor p = new ImageProcessor(downloader(), image -> "x");
        assertEquals(new ImageOutcome.PermanentError("invalid link"), p.process(null));
    }

    @Test
    void downloadErrorsPassThrough() throws IOException {
        ImageProcessor p = new ImageProcessor(downloader(), image -> "x");
        assertEquals(new ImageOutcome.PermanentError("HTTP 404"), p.process(server.url("/status/404")));
        assertTempEmpty();
    }

    @Test
    void endToEndWithTheRealEngine() throws Exception {
        try (TesseractEngine engine = new TesseractEngine(Tessdata.folderOrSkip())) {
            ImageProcessor p = new ImageProcessor(downloader(), engine);
            ImageOutcome ok = p.process(server.url("/image.png"));
            assertTrue(ok instanceof ImageOutcome.Success s && s.text().contains("HELLO"), ok.toString());
            assertEquals(new ImageOutcome.PermanentError("not an image"), p.process(server.url("/html")));
            assertTempEmpty();
        }
    }
}
