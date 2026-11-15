import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/** Read-only GETs of the two barcodesoft links with the JDK's HttpClient, as the worker's downloader does (redirects: NORMAL). */
public class Barcodesoft {
    public static void main(String[] args) {
        List<String> links = List.of("http://www.barcodesoft.com/barcode-image/ocrbrep.png",
                "http://www.barcodesoft.com/barcode-image/ocramapping.jpg");
        for (String link : links) {
            for (HttpClient.Version version : List.of(HttpClient.Version.HTTP_2, HttpClient.Version.HTTP_1_1)) {
                for (int run = 1; run <= 3; run++) {
                    HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15))
                            .followRedirects(HttpClient.Redirect.NORMAL).version(version).build();
                    long t = System.nanoTime();
                    String result;
                    try {
                        HttpResponse<byte[]> r = client.send(HttpRequest.newBuilder(URI.create(link)).GET().timeout(Duration.ofSeconds(30)).build(),
                                HttpResponse.BodyHandlers.ofByteArray());
                        result = "status=" + r.statusCode() + " protocol=" + r.version() + " bytes=" + r.body().length + " finalUri=" + r.uri();
                    } catch (Exception e) {
                        Throwable c = e;
                        StringBuilder chain = new StringBuilder();
                        while (c != null) {
                            chain.append(c.getClass().getSimpleName()).append(": ").append(c.getMessage()).append(" <- ");
                            c = c.getCause();
                        }
                        result = "EXCEPTION " + chain;
                    }
                    System.out.println(link.substring(link.lastIndexOf('/') + 1) + " | requested " + version + " run " + run + " | "
                            + (System.nanoTime() - t) / 1_000_000 + " ms | " + result);
                }
            }
        }
    }
}
