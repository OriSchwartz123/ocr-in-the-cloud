package dsp.ocr.worker;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Downloads an image to a temporary file (design D2, decision 0013). A download always ends within the total timeout,
 * and never reads more than the byte limit. Safe for several threads: it holds one {@link HttpClient}.
 */
public final class ImageDownloader {
    static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(15);
    static final Duration DEFAULT_TOTAL_TIMEOUT = Duration.ofSeconds(30);
    static final long DEFAULT_MAX_BYTES = 10L * 1024 * 1024;

    private final HttpClient client;
    private final Duration totalTimeout;
    private final long maxBytes;
    private final Path tempFolder;

    public ImageDownloader() {
        this(DEFAULT_CONNECT_TIMEOUT, DEFAULT_TOTAL_TIMEOUT, DEFAULT_MAX_BYTES, Path.of(System.getProperty("java.io.tmpdir")));
    }

    public ImageDownloader(Duration connectTimeout, Duration totalTimeout, long maxBytes, Path tempFolder) {
        // Redirect.NORMAL follows every redirect except one from https to http (0013).
        this.client = HttpClient.newBuilder().connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NORMAL).build();
        this.totalTimeout = totalTimeout;
        this.maxBytes = maxBytes;
        this.tempFolder = tempFolder;
    }

    /**
     * Downloads the image at the link to a new temporary file and returns it; the caller deletes it.
     * On any failure, no file is left behind.
     *
     * @throws ImageError with the permanent or transient outcome of the failure
     */
    public Path download(String link) throws ImageError {
        URI uri = parse(link);
        HttpRequest request = HttpRequest.newBuilder(uri).GET().build();
        Path file;
        try {
            file = Files.createTempFile(tempFolder, "ocr-", ".img");
        } catch (IOException e) {
            throw new ImageError(new ImageOutcome.TransientError("cannot create a temporary file: " + e.getMessage()), e);
        }
        FileHandler handler = new FileHandler(file, maxBytes);
        CompletableFuture<HttpResponse<Path>> future = client.sendAsync(request, handler);
        try {
            // The total deadline covers connecting, the headers and the whole body. The request timeout of HttpClient
            // covers only the time until the headers arrive, so a server that stalls in the body would block forever.
            future.get(totalTimeout.toMillis(), TimeUnit.MILLISECONDS);
            return file;
        } catch (ExecutionException e) {
            cleanUp(future, handler, file);
            // If this downloader itself rejected the response (a status other than 200, a size above the limit), that is the
            // answer, whatever exception the client's future carries: on an HTTP/2 stream our own cancel makes the client fail
            // with "IOException: Stream N cancelled", and that must not turn a 404 into a transient error (0013).
            ImageError rejection = handler.ownRejection();
            throw rejection != null ? rejection : toImageError(e);
        } catch (TimeoutException e) {
            cleanUp(future, handler, file);
            throw new ImageError(new ImageOutcome.TransientError("timeout after " + totalTimeout.toSeconds() + " seconds"), e);
        } catch (InterruptedException e) {
            cleanUp(future, handler, file);
            Thread.currentThread().interrupt();
            throw new ImageError(new ImageOutcome.TransientError("interrupted"), e);
        }
    }

    private static URI parse(String link) throws ImageError {
        try {
            URI uri = new URI(link);
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if ((scheme.equals("http") || scheme.equals("https")) && uri.getHost() != null) {
                return uri;
            }
        } catch (URISyntaxException | NullPointerException e) {
            // falls through to the error below
        }
        throw ImageError.permanent("invalid link");
    }

    private static ImageError toImageError(ExecutionException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ImageError imageError) {
                return imageError;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return new ImageError(ErrorClassifier.classifyException(e), e);
    }

    private static void cleanUp(CompletableFuture<?> future, FileHandler handler, Path file) {
        future.cancel(true); // stops the exchange and closes the connection (JDK 16 and later)
        handler.close();     // so that the file can be deleted also on Windows
        try {
            Files.deleteIfExists(file);
        } catch (IOException ignored) {
            // nothing more can be done; the file is in the temporary folder
        }
    }

    /** Decides by the status and the headers, before the body, whether the body is read at all. */
    private static final class FileHandler implements HttpResponse.BodyHandler<Path> {
        private final Path file;
        private final long maxBytes;
        private volatile FileSubscriber subscriber;

        FileHandler(Path file, long maxBytes) {
            this.file = file;
            this.maxBytes = maxBytes;
        }

        @Override
        public HttpResponse.BodySubscriber<Path> apply(HttpResponse.ResponseInfo info) {
            ImageError rejection = null;
            if (info.statusCode() != 200) {
                rejection = new ImageError(ErrorClassifier.classifyStatus(info.statusCode()));
            } else {
                OptionalLong length = info.headers().firstValueAsLong("Content-Length");
                if (length.isPresent() && length.getAsLong() > maxBytes) {
                    rejection = tooLarge(maxBytes);
                }
            }
            subscriber = new FileSubscriber(file, maxBytes, rejection);
            return subscriber;
        }

        void close() {
            FileSubscriber s = subscriber;
            if (s != null) {
                s.close();
            }
        }

        /** The rejection of the response by this downloader, or null if it did not reject it. */
        ImageError ownRejection() {
            FileSubscriber s = subscriber;
            return s == null ? null : s.ownRejection;
        }
    }

    private static ImageError tooLarge(long maxBytes) {
        return ImageError.permanent("image too large: more than " + maxBytes / (1024 * 1024) + " MB");
    }

    /** Writes the body to the file and counts the bytes; cancels as soon as the limit is passed. */
    private static final class FileSubscriber implements HttpResponse.BodySubscriber<Path> {
        private final Path file;
        private final long maxBytes;
        private final ImageError rejection;
        private final CompletableFuture<Path> result = new CompletableFuture<>();
        /** Set before the cancel, so that the caller can report it even if the client fails with its own exception. */
        private volatile ImageError ownRejection;
        private Flow.Subscription subscription;
        private FileChannel channel;
        private long received;
        private boolean closed;

        FileSubscriber(Path file, long maxBytes, ImageError rejection) {
            this.file = file;
            this.maxBytes = maxBytes;
            this.rejection = rejection;
        }

        @Override
        public CompletableFuture<Path> getBody() {
            return result;
        }

        @Override
        public synchronized void onSubscribe(Flow.Subscription s) {
            subscription = s;
            if (rejection != null) {
                // The result first, and only then the cancel: on an HTTP/2 stream the cancel is a RST_STREAM, and the client's own
                // "IOException: Stream N cancelled" would otherwise reach the caller before our error, and a 404 would be read as
                // a transient error (docs/experiments/barcodesoft-http2.md). The body is not read.
                ownRejection = rejection;
                result.completeExceptionally(rejection);
                s.cancel();
                return;
            }
            try {
                channel = FileChannel.open(file, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
                s.request(1);
            } catch (IOException e) {
                result.completeExceptionally(e);
                s.cancel();
            }
        }

        @Override
        public synchronized void onNext(List<ByteBuffer> items) {
            if (closed) {
                return;
            }
            try {
                for (ByteBuffer buffer : items) {
                    received += buffer.remaining();
                    if (received > maxBytes) {
                        ownRejection = tooLarge(maxBytes);
                        result.completeExceptionally(ownRejection); // before the cancel, as in onSubscribe
                        subscription.cancel();
                        close();
                        return;
                    }
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                }
                subscription.request(1);
            } catch (IOException e) {
                result.completeExceptionally(e);
                subscription.cancel();
                close();
            }
        }

        @Override
        public synchronized void onError(Throwable error) {
            close();
            result.completeExceptionally(error);
        }

        @Override
        public synchronized void onComplete() {
            if (closed) {
                return;
            }
            close();
            result.complete(file);
        }

        synchronized void close() {
            closed = true;
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException ignored) {
                    // closing a file we only wrote to
                }
                channel = null;
            }
        }
    }
}
