package dsp.ocr.worker;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A local HTTP server for the tests (design D6): no internet. One path per case. Paths:
 * /image.png, /slow, /redirect, /status/{code}, /html, /empty, /big-content-length, /big-no-length.
 * The stalled and truncated cases need raw sockets: see {@link #stalledServer} and {@link #truncatedServer}.
 */
final class TestServer implements AutoCloseable {
    static final int TWENTY_MB = 20 * 1024 * 1024;

    private final HttpServer server;
    /** Bytes of the 20 MB and the unlimited bodies that the server managed to write before the client went away. */
    final AtomicLong bigContentLengthBytesWritten = new AtomicLong();
    final AtomicLong bigNoLengthBytesWritten = new AtomicLong();
    /** /slow answers with the image only after this latch is counted down (or after 60 seconds, so no test hangs). */
    final CountDownLatch slowGate = new CountDownLatch(1);

    TestServer(byte[] image) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        // A cached pool: a handler that is stuck writing to a client that went away must not block the others.
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/image.png", ex -> reply(ex, 200, "image/png", image));
        server.createContext("/slow", ex -> {
            try {
                slowGate.await(60, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            reply(ex, 200, "image/png", image);
        });
        server.createContext("/redirect", ex -> {
            ex.getResponseHeaders().add("Location", "/image.png");
            ex.sendResponseHeaders(301, -1);
            ex.close();
        });
        server.createContext("/status/", ex -> {
            int code = Integer.parseInt(ex.getRequestURI().getPath().substring("/status/".length()));
            ex.sendResponseHeaders(code, -1);
            ex.close();
        });
        server.createContext("/html", ex -> reply(ex, 200, "text/html", "<html><body>hello</body></html>".getBytes(StandardCharsets.UTF_8)));
        server.createContext("/empty", ex -> reply(ex, 200, "image/png", new byte[0]));
        server.createContext("/big-content-length", ex -> stream(ex, TWENTY_MB, TWENTY_MB, bigContentLengthBytesWritten));
        server.createContext("/big-no-length", ex -> stream(ex, 0, 12 * 1024 * 1024, bigNoLengthBytesWritten));
        server.start();
    }

    String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private static void reply(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        if (body.length > 0) {
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        }
        ex.close();
    }

    /** declared = 0 means chunked (no Content-Length). Writes until done or until the client goes away. */
    private static void stream(HttpExchange ex, long declared, long total, AtomicLong written) throws IOException {
        ex.sendResponseHeaders(200, declared);
        byte[] chunk = new byte[64 * 1024];
        try (OutputStream out = ex.getResponseBody()) {
            for (long sent = 0; sent < total; sent += chunk.length) {
                out.write(chunk);
                written.addAndGet(chunk.length);
            }
        } catch (IOException clientGone) {
            // expected: the client stopped reading
        }
    }

    /** A free port on which nothing listens. */
    static int closedPort() throws IOException {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return s.getLocalPort();
        }
    }

    /** Accepts one connection, reads the request and sends nothing. {@code closedByClient} counts down when the client closes. */
    static RawServer stalledServer(CountDownLatch closedByClient) throws IOException {
        return new RawServer(socket -> {
            InputStream in = socket.getInputStream();
            while (in.read() != -1) {
                // the request bytes, then the end of the stream when the client closes
            }
            closedByClient.countDown();
        });
    }

    /** Sends status 200 with Content-Length 1000, then 3 bytes, then closes the connection. */
    static RawServer truncatedServer() throws IOException {
        return new RawServer(socket -> {
            InputStream in = socket.getInputStream();
            byte[] buffer = new byte[4096];
            in.read(buffer); // the request
            OutputStream out = socket.getOutputStream();
            out.write("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\nabc".getBytes(StandardCharsets.US_ASCII));
            out.flush();
        });
    }

    @Override
    public void close() {
        server.stop(0);
        ((java.util.concurrent.ExecutorService) server.getExecutor()).shutdownNow();
    }

    interface SocketHandler {
        void handle(Socket socket) throws IOException;
    }

    static final class RawServer implements AutoCloseable {
        private final ServerSocket serverSocket;

        RawServer(SocketHandler handler) throws IOException {
            serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            Thread thread = new Thread(() -> {
                try (Socket socket = serverSocket.accept()) {
                    handler.handle(socket);
                } catch (IOException ignored) {
                    // the test is over or the client went away
                }
            });
            thread.setDaemon(true);
            thread.start();
        }

        String url() {
            return "http://127.0.0.1:" + serverSocket.getLocalPort() + "/a.png";
        }

        @Override
        public void close() throws IOException {
            serverSocket.close();
        }
    }
}
