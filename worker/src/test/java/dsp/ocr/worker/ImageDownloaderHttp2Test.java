package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Task 9.1 of ec2-deployment, test first (0013, {@code docs/experiments/barcodesoft-http2.md}): the downloader on an HTTP/2
 * stream. Every other test of the downloader runs against {@link TestServer}, which speaks only HTTP/1.1, where cancelling a
 * response closes the connection quietly; on an HTTP/2 stream the cancel is a {@code RST_STREAM}, and the client's own
 * {@code IOException: Stream N cancelled} could reach the caller instead of the downloader's error. A response that the
 * downloader rejects (a status other than 200, a {@code Content-Length} above the limit, a body that passes the limit) must end
 * with that rejection, as it does on HTTP/1.1.
 */
class ImageDownloaderHttp2Test {
    private static Http2TestServer server;

    @TempDir
    Path folder;

    @BeforeAll
    static void start() throws Exception {
        server = new Http2TestServer(TestImages.text("HELLO"));
    }

    @AfterAll
    static void stop() {
        server.close();
    }

    private ImageDownloader downloader() {
        return new ImageDownloader(ImageDownloader.DEFAULT_CONNECT_TIMEOUT, ImageDownloader.DEFAULT_TOTAL_TIMEOUT,
                ImageDownloader.DEFAULT_MAX_BYTES, folder);
    }

    private ImageOutcome outcomeOf(String path) {
        ImageError error = assertThrows(ImageError.class, () -> downloader().download(server.url(path)));
        return error.outcome();
    }

    private void assertNoFileLeft() throws IOException {
        try (var files = Files.list(folder)) {
            assertEquals(0, files.count(), "no temporary file is left");
        }
    }

    @Test
    void anImageIsDownloadedOverHttp2() throws IOException, ImageError {
        int before = server.streams.get();
        Path file = downloader().download(server.url("/image.png"));
        assertTrue(Files.size(file) > 0);
        Files.delete(file);
        assertEquals(before + 1, server.streams.get(), "the request went over an HTTP/2 stream, not over HTTP/1.1");
    }

    @RepeatedTest(10)
    void aStatus404OverHttp2IsHttp404AndNotACancelledStream() throws IOException {
        int before = server.streams.get();
        ImageOutcome outcome = outcomeOf("/status/404");
        assertEquals(new ImageOutcome.PermanentError("HTTP 404"), outcome);
        assertEquals(before + 1, server.streams.get(), "the answer came over an HTTP/2 stream");
        assertNoFileLeft();
    }

    @RepeatedTest(10)
    void aContentLengthAboveTheLimitOverHttp2IsImageTooLargeAndNotACancelledStream() throws IOException {
        int before = server.streams.get();
        ImageOutcome outcome = outcomeOf("/big-content-length");
        assertEquals(new ImageOutcome.PermanentError("image too large: more than 10 MB"), outcome);
        assertEquals(before + 1, server.streams.get(), "the answer came over an HTTP/2 stream");
        assertNoFileLeft();
    }

    @RepeatedTest(10)
    void aBodyThatPassesTheLimitOverHttp2IsImageTooLargeAndNotACancelledStream() throws IOException {
        int before = server.streams.get();
        ImageOutcome outcome = outcomeOf("/big-no-length");
        assertEquals(new ImageOutcome.PermanentError("image too large: more than 10 MB"), outcome);
        assertEquals(before + 1, server.streams.get(), "the answer came over an HTTP/2 stream");
        assertNoFileLeft();
    }
}
