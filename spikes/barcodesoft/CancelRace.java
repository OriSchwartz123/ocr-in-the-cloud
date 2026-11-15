import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

/**
 * The worker's pattern, alone: for a status other than 200 the subscriber cancels the subscription in onSubscribe and
 * completes its own result with a marker exception. What does the future of sendAsync give: the marker, or an IOException?
 * The same GET over HTTP/2 and over HTTP/1.1, 10 runs each. Read-only GETs.
 */
public class CancelRace {
    static final class Marker extends RuntimeException {
        Marker() {
            super("the worker's own rejection");
        }
    }

    public static void main(String[] args) throws Exception {
        String link = args[0];
        for (HttpClient.Version version : List.of(HttpClient.Version.HTTP_2, HttpClient.Version.HTTP_1_1)) {
            int marker = 0;
            int other = 0;
            StringBuilder others = new StringBuilder();
            for (int run = 1; run <= 10; run++) {
                HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                        .followRedirects(HttpClient.Redirect.NORMAL).version(version).build();
                CompletableFuture<HttpResponse<Void>> future = client.sendAsync(HttpRequest.newBuilder(URI.create(link)).GET().build(),
                        info -> new HttpResponse.BodySubscriber<Void>() {
                            final CompletableFuture<Void> result = new CompletableFuture<>();

                            @Override
                            public CompletableFuture<Void> getBody() {
                                return result;
                            }

                            @Override
                            public void onSubscribe(Flow.Subscription s) {
                                if (info.statusCode() != 200) {
                                    s.cancel();
                                    result.completeExceptionally(new Marker());
                                } else {
                                    s.request(1);
                                }
                            }

                            @Override
                            public void onNext(List<ByteBuffer> item) {
                            }

                            @Override
                            public void onError(Throwable t) {
                                result.completeExceptionally(t);
                            }

                            @Override
                            public void onComplete() {
                                result.complete(null);
                            }
                        });
                try {
                    future.get(30, TimeUnit.SECONDS);
                    other++;
                    others.append(" [no exception]");
                } catch (ExecutionException e) {
                    Throwable root = e;
                    boolean isMarker = false;
                    for (Throwable t = e; t != null; t = t.getCause()) {
                        if (t instanceof Marker) {
                            isMarker = true;
                        }
                    }
                    if (isMarker) {
                        marker++;
                    } else {
                        other++;
                        while (root.getCause() != null) {
                            root = root.getCause();
                        }
                        others.append(" [").append(e.getCause().getClass().getSimpleName()).append(": ").append(e.getCause().getMessage()).append(']');
                    }
                }
            }
            System.out.println(link.substring(link.lastIndexOf('/') + 1) + " | " + version + " | 10 runs: the marker (the 404 reaches the worker) "
                    + marker + ", something else " + other + others);
        }
    }
}
