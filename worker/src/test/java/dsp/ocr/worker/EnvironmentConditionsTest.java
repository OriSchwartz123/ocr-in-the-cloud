package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Task 8.1 of worker-loop (P2): the four conditions of the worker's own environment that the code classifies as transient
 * by the default rule of 0007. No test needs the internet.
 */
class EnvironmentConditionsTest {
    @TempDir
    Path temp;

    @Test
    void noTemporaryFolderIsATransientError() throws IOException {
        Path missing = temp.resolve("does-not-exist");
        ImageDownloader downloader = new ImageDownloader(Duration.ofSeconds(5), Duration.ofSeconds(10),
                ImageDownloader.DEFAULT_MAX_BYTES, missing);
        try (TestServer server = new TestServer(TestImages.text("HELLO"))) {
            ImageOutcome outcome = new ImageProcessor(downloader, image -> "unused").process(server.url("/image.png"));

            assertInstanceOf(ImageOutcome.TransientError.class, outcome);
            assertTrue(((ImageOutcome.TransientError) outcome).reason().contains("temporary file"), outcome.toString());
        }
    }

    @Test
    void anInterruptedDownloadIsATransientErrorAndTheThreadStaysInterrupted() throws Exception {
        CountDownLatch closedByClient = new CountDownLatch(1);
        ImageDownloader downloader = new ImageDownloader(Duration.ofSeconds(5), Duration.ofSeconds(30),
                ImageDownloader.DEFAULT_MAX_BYTES, temp);
        AtomicReference<ImageOutcome> outcome = new AtomicReference<>();
        AtomicReference<Boolean> stillInterrupted = new AtomicReference<>();
        try (TestServer.RawServer stalled = TestServer.stalledServer(closedByClient)) {
            Thread thread = new Thread(() -> {
                outcome.set(new ImageProcessor(downloader, image -> "unused").process(stalled.url()));
                stillInterrupted.set(Thread.currentThread().isInterrupted());
            });
            thread.start();
            Thread.sleep(300); // the download is waiting for the server, which never answers
            thread.interrupt();
            thread.join(10_000);

            assertEquals(false, thread.isAlive());
            assertInstanceOf(ImageOutcome.TransientError.class, outcome.get());
            assertEquals(true, stillInterrupted.get(), "the thread is still marked as interrupted");
            assertTrue(closedByClient.await(10, TimeUnit.SECONDS), "the connection was closed");
        }
    }

    @Test
    void anEngineThatWasClosedGivesATransientError() throws Exception {
        TesseractEngine engine = new TesseractEngine(Tessdata.folderOrSkip());
        engine.close();
        try (TestServer server = new TestServer(TestImages.text("HELLO"))) {
            ImageDownloader downloader = new ImageDownloader(Duration.ofSeconds(5), Duration.ofSeconds(10),
                    ImageDownloader.DEFAULT_MAX_BYTES, temp);

            ImageOutcome outcome = new ImageProcessor(downloader, engine).process(server.url("/image.png"));

            assertInstanceOf(ImageOutcome.TransientError.class, outcome);
        }
    }

    @Test
    void aDownloadedFileThatIsGoneBeforeTheEngineReadsItsSizeGivesATransientError() throws Exception {
        try (TesseractEngine engine = new TesseractEngine(Tessdata.folderOrSkip())) {
            ImageError error = assertThrows(ImageError.class, () -> engine.recognize(temp.resolve("deleted.img")));

            assertInstanceOf(ImageOutcome.TransientError.class, error.outcome());
            assertTrue(((ImageOutcome.TransientError) error.outcome()).reason().contains("cannot read"), error.getMessage());
        }
    }
}
