package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ImageDownloaderTest {
    private static final byte[] IMAGE = TestImages.blank();
    private static TestServer server;

    @TempDir
    Path temp;

    @BeforeAll
    static void startServer() throws IOException {
        server = new TestServer(IMAGE);
    }

    @AfterAll
    static void stopServer() {
        server.close();
    }

    private ImageDownloader downloader() {
        return new ImageDownloader(Duration.ofSeconds(5), Duration.ofSeconds(10), ImageDownloader.DEFAULT_MAX_BYTES, temp);
    }

    private ImageOutcome failureOf(ImageDownloader downloader, String link) {
        return assertThrows(ImageError.class, () -> downloader.download(link)).outcome();
    }

    private void assertNoFilesLeft() throws IOException {
        try (var files = Files.list(temp)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void helperServesTheImage() throws Exception {
        HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(server.url("/image.png"))).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode());
        assertArrayEquals(IMAGE, response.body());
    }

    @Test
    void downloadsTheImageToAFile() throws Exception {
        Path file = downloader().download(server.url("/image.png"));
        assertArrayEquals(IMAGE, Files.readAllBytes(file));
    }

    @Test
    void invalidLinksAreRejectedWithoutAConnection() throws IOException {
        for (String link : new String[] {"ftp://example.com/a.png", "http://exa mple.com/a.png", "not a link", "", "http:///a.png"}) {
            assertEquals(new ImageOutcome.PermanentError("invalid link"), failureOf(downloader(), link), link);
        }
        assertNoFilesLeft();
    }

    @Test
    void notFoundAndForbiddenArePermanent() throws IOException {
        assertEquals(new ImageOutcome.PermanentError("HTTP 404"), failureOf(downloader(), server.url("/status/404")));
        assertEquals(new ImageOutcome.PermanentError("HTTP 403"), failureOf(downloader(), server.url("/status/403")));
        assertNoFilesLeft();
    }

    @Test
    void serverErrorAndTooManyRequestsAreTransient() throws IOException {
        assertInstanceOf(ImageOutcome.TransientError.class, failureOf(downloader(), server.url("/status/503")));
        assertInstanceOf(ImageOutcome.TransientError.class, failureOf(downloader(), server.url("/status/429")));
        assertNoFilesLeft();
    }

    @Test
    void redirectToTheImageIsFollowed() throws Exception {
        Path file = downloader().download(server.url("/redirect"));
        assertArrayEquals(IMAGE, Files.readAllBytes(file));
    }

    @Test
    void contentLengthAboveTheLimitIsRefusedWithoutReadingTheBody() throws Exception {
        ImageOutcome outcome = failureOf(downloader(), server.url("/big-content-length"));
        assertTrue(outcome instanceof ImageOutcome.PermanentError p && p.description().startsWith("image too large"), outcome.toString());
        Thread.sleep(500); // let the server notice that the client went away
        assertTrue(server.bigContentLengthBytesWritten.get() < TestServer.TWENTY_MB,
                "the server wrote the whole body: " + server.bigContentLengthBytesWritten.get());
        assertNoFilesLeft();
    }

    @Test
    void bodyAboveTheLimitWithoutContentLengthIsRefused() throws Exception {
        ImageOutcome outcome = failureOf(downloader(), server.url("/big-no-length"));
        assertTrue(outcome instanceof ImageOutcome.PermanentError p && p.description().startsWith("image too large"), outcome.toString());
        assertNoFilesLeft();
    }

    @Test
    void bodyClosedInTheMiddleIsTransient() throws Exception {
        try (TestServer.RawServer raw = TestServer.truncatedServer()) {
            assertInstanceOf(ImageOutcome.TransientError.class, failureOf(downloader(), raw.url()));
        }
        assertNoFilesLeft();
    }

    @Test
    void aServerThatDoesNotAnswerEndsInATransientErrorAndTheConnectionIsClosed() throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        ImageDownloader quick = new ImageDownloader(Duration.ofSeconds(1), Duration.ofSeconds(1), ImageDownloader.DEFAULT_MAX_BYTES, temp);
        try (TestServer.RawServer raw = TestServer.stalledServer(closed)) {
            long start = System.nanoTime();
            ImageOutcome outcome = failureOf(quick, raw.url());
            long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
            assertInstanceOf(ImageOutcome.TransientError.class, outcome);
            assertTrue(seconds <= 3, "took " + seconds + " seconds");
            assertTrue(closed.await(5, TimeUnit.SECONDS), "the server did not see the connection close");
        }
        assertNoFilesLeft();
    }

    @Test
    void nothingListeningIsTransient() throws Exception {
        String link = "http://127.0.0.1:" + TestServer.closedPort() + "/a.png";
        assertInstanceOf(ImageOutcome.TransientError.class, failureOf(downloader(), link));
        assertNoFilesLeft();
    }

    @Test
    void unknownHostIsPermanent() throws IOException {
        ImageOutcome outcome = failureOf(downloader(), "http://host-that-does-not-exist.invalid/a.png");
        // A DNS server that answers for names that do not exist would break this test: the outcome says what it got.
        assertEquals(new ImageOutcome.PermanentError("host not found"), outcome, "got " + outcome);
        assertNoFilesLeft();
    }
}
