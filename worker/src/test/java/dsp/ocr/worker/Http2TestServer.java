package dsp.ocr.worker;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpServerUpgradeHandler;
import io.netty.handler.codec.http2.DefaultHttp2DataFrame;
import io.netty.handler.codec.http2.DefaultHttp2Headers;
import io.netty.handler.codec.http2.DefaultHttp2HeadersFrame;
import io.netty.handler.codec.http2.Http2CodecUtil;
import io.netty.handler.codec.http2.Http2FrameCodecBuilder;
import io.netty.handler.codec.http2.Http2HeadersFrame;
import io.netty.handler.codec.http2.Http2MultiplexHandler;
import io.netty.handler.codec.http2.Http2ServerUpgradeCodec;
import io.netty.util.AsciiString;
import io.netty.util.ReferenceCountUtil;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A local server that speaks HTTP/2 over cleartext (h2c, by the {@code Upgrade} of HTTP/1.1, which is what the JDK's
 * {@code HttpClient} offers for an {@code http} link), for the tests of the downloader (ec2-deployment, task 9.1). The JDK's
 * own {@code HttpServer}, behind {@link TestServer}, speaks only HTTP/1.1, so no test could show what the downloader does on
 * an HTTP/2 stream. It uses the Netty classes that the AWS SDK already brings (no new dependency). Paths:
 *
 * <ul>
 *   <li>{@code /image.png}: 200 with the image.</li>
 *   <li>{@code /status/404}: 404 with a short text body, as {@code barcodesoft.com} answers.</li>
 *   <li>{@code /big-content-length}: 200 with {@code Content-Length} of 11 MB, and the body sent on.</li>
 *   <li>{@code /big-no-length}: 200 with no {@code Content-Length}, and 12 MB of body.</li>
 * </ul>
 *
 * {@link #streams} counts the requests that arrived as HTTP/2 streams, so that a test can show that the answer did go over
 * HTTP/2 and did not fall back to HTTP/1.1.
 */
final class Http2TestServer implements AutoCloseable {
    static final int ELEVEN_MB = 11 * 1024 * 1024;
    static final int TWELVE_MB = 12 * 1024 * 1024;
    private static final int CHUNK = 64 * 1024;

    final AtomicInteger streams = new AtomicInteger();
    private final EventLoopGroup group = new NioEventLoopGroup(2);
    private final Channel server;
    private final byte[] image;

    Http2TestServer(byte[] image) throws InterruptedException {
        this.image = image;
        server = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel channel) {
                        HttpServerCodec codec = new HttpServerCodec();
                        HttpServerUpgradeHandler upgrade = new HttpServerUpgradeHandler(codec, protocol -> {
                            if (AsciiString.contentEquals(Http2CodecUtil.HTTP_UPGRADE_PROTOCOL_NAME, protocol)) {
                                return new Http2ServerUpgradeCodec(Http2FrameCodecBuilder.forServer().build(),
                                        new Http2MultiplexHandler(new ChannelInitializer<Channel>() {
                                            @Override
                                            protected void initChannel(Channel stream) {
                                                stream.pipeline().addLast(new StreamHandler());
                                            }
                                        }));
                            }
                            return null;
                        });
                        channel.pipeline().addLast(codec, upgrade);
                    }
                }).bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0)).sync().channel();
    }

    String url(String path) {
        return "http://127.0.0.1:" + ((InetSocketAddress) server.localAddress()).getPort() + path;
    }

    @Override
    public void close() {
        server.close();
        group.shutdownGracefully(0, 1, java.util.concurrent.TimeUnit.SECONDS);
    }

    private final class StreamHandler extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object message) {
            try {
                if (message instanceof Http2HeadersFrame headers) {
                    streams.incrementAndGet();
                    respond(ctx, headers.headers().path().toString());
                }
            } finally {
                ReferenceCountUtil.release(message);
            }
        }

        private void respond(ChannelHandlerContext ctx, String path) {
            switch (path) {
                case "/image.png" -> {
                    send(ctx, new DefaultHttp2Headers().status("200").set("content-type", "image/png")
                            .setInt("content-length", image.length), image, true);
                }
                case "/status/404" -> {
                    byte[] body = "Not Found".getBytes(StandardCharsets.UTF_8);
                    send(ctx, new DefaultHttp2Headers().status("404").set("content-type", "text/plain")
                            .setInt("content-length", body.length), body, true);
                }
                case "/big-content-length" -> {
                    // The header promises 11 MB; the body follows, as much as the client's window lets through.
                    ctx.write(new DefaultHttp2HeadersFrame(new DefaultHttp2Headers().status("200").set("content-type", "image/png")
                            .setInt("content-length", ELEVEN_MB), false));
                    sendBody(ctx, ELEVEN_MB);
                }
                case "/big-no-length" -> {
                    ctx.write(new DefaultHttp2HeadersFrame(new DefaultHttp2Headers().status("200").set("content-type", "image/png"), false));
                    sendBody(ctx, TWELVE_MB);
                }
                default -> send(ctx, new DefaultHttp2Headers().status("500"), new byte[0], true);
            }
        }

        private void send(ChannelHandlerContext ctx, io.netty.handler.codec.http2.Http2Headers headers, byte[] body, boolean end) {
            ctx.write(new DefaultHttp2HeadersFrame(headers, body.length == 0 && end));
            if (body.length > 0) {
                ctx.write(new DefaultHttp2DataFrame(Unpooled.wrappedBuffer(body), end));
            }
            ctx.flush();
        }

        private void sendBody(ChannelHandlerContext ctx, int total) {
            for (int sent = 0; sent < total && ctx.channel().isActive(); sent += CHUNK) {
                int size = Math.min(CHUNK, total - sent);
                ctx.write(new DefaultHttp2DataFrame(Unpooled.wrappedBuffer(new byte[size]), sent + size >= total));
            }
            ctx.flush();
        }
    }
}
