package spike.ocr.runner;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import spike.ocr.OcrEngine;
import spike.ocr.bytedeco.BytedecoTesseractEngine;
import spike.ocr.javaocr.JavaOcrEngine;
import spike.ocr.tess4j.Tess4jEngine;

/**
 * OCR comparison spike. Downloads the first N images of the input file once,
 * runs every engine on them, and writes a markdown report.
 *
 * Usage (run from the repository root):
 *   java -jar spikes/ocr-comparison/dist/ocr-comparison.jar [inputFile] [N]
 *        [--tessdata DIR] [--out DIR] [--engines tess4j,bytedeco,javaocr]
 *
 * Defaults: inputFile = samples/input-example.txt, N = 5,
 *   tessdata = environment variable TESSDATA_PREFIX,
 *   out = spikes/ocr-comparison/results, engines = all three.
 *
 * Method and results: docs/experiments/ocr-comparison.md
 */
public class Main {

    private static final int PREVIEW_CHARS = 100;

    // ---- What we measure ----

    /** One downloaded image, or the reason it could not be downloaded. */
    record Download(int line, String url, File file, String error) {}

    /** One engine on one image. */
    record ImageResult(Download image, long millis, int textLength, String preview, String error) {}

    /** JVM memory right after an engine finished and was closed. */
    record Memory(long heapUsedMb, long heapCommittedMb, String processRss) {}

    /** One engine on all images. */
    record EngineResult(String name, long initMillis, String initError, List<ImageResult> images, Memory memory) {}

    public static void main(String[] args) throws Exception {
        // ---- Arguments ----
        Path input = Path.of("samples/input-example.txt");
        int n = 5;
        String tessdataArg = System.getenv("TESSDATA_PREFIX");
        Path outDir = Path.of("spikes/ocr-comparison/results");
        List<String> engineNames = List.of("tess4j", "bytedeco", "javaocr");

        List<String> positional = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--tessdata" -> tessdataArg = args[++i];
                case "--out" -> outDir = Path.of(args[++i]);
                case "--engines" -> engineNames = List.of(args[++i].split(","));
                default -> positional.add(args[i]);
            }
        }
        if (positional.size() > 0) input = Path.of(positional.get(0));
        if (positional.size() > 1) n = Integer.parseInt(positional.get(1));

        Path tessdata = tessdataArg == null ? null : Path.of(tessdataArg);
        boolean needsTessdata = engineNames.contains("tess4j") || engineNames.contains("bytedeco");
        if (needsTessdata && (tessdata == null || !Files.isRegularFile(tessdata.resolve("eng.traineddata")))) {
            System.err.println("eng.traineddata not found. Pass --tessdata <folder that contains eng.traineddata>,"
                    + " or set the environment variable TESSDATA_PREFIX to that folder. Got: " + tessdata);
            System.exit(2);
        }

        // ---- Download the first N images once ----
        Path downloadDir = Files.createTempDirectory("ocr-comparison-");
        List<Download> downloads = downloadImages(input, n, downloadDir);

        // ---- Run every engine on the same images ----
        List<EngineResult> results = new ArrayList<>();
        for (String engineName : engineNames) {
            OcrEngine engine = switch (engineName.trim()) {
                case "tess4j" -> new Tess4jEngine(tessdata);
                case "bytedeco" -> new BytedecoTesseractEngine(tessdata);
                case "javaocr" -> new JavaOcrEngine();
                default -> throw new IllegalArgumentException("Unknown engine: " + engineName);
            };
            System.out.println("Running " + engine.name() + " ...");
            results.add(runEngine(engine, downloads));
        }

        // ---- Report ----
        Files.createDirectories(outDir);
        Path report = outDir.resolve("ocr-comparison-" + osKey() + ".md");
        Files.writeString(report, toMarkdown(input, n, tessdata, downloads, results), StandardCharsets.UTF_8);
        System.out.println("Results written to " + report.toAbsolutePath());

        for (Download d : downloads) {
            if (d.file() != null) Files.deleteIfExists(d.file().toPath());
        }
        Files.deleteIfExists(downloadDir);
    }

    // ---- Download ----

    static List<Download> downloadImages(Path input, int n, Path dir) throws IOException {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        List<String> lines = Files.readAllLines(input, StandardCharsets.UTF_8);
        List<Download> downloads = new ArrayList<>();
        for (int i = 0; i < lines.size() && downloads.size() < n; i++) {
            String url = lines.get(i).trim();
            if (url.isEmpty()) continue;
            Path file = dir.resolve("line" + (i + 1) + extension(url));
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(30))
                        .header("User-Agent", "ocr-comparison-spike")
                        .build();
                HttpResponse<Path> response = http.send(request, HttpResponse.BodyHandlers.ofFile(file));
                if (response.statusCode() != 200) {
                    Files.deleteIfExists(file);
                    downloads.add(new Download(i + 1, url, null, "HTTP " + response.statusCode()));
                } else {
                    downloads.add(new Download(i + 1, url, file.toFile(), null));
                }
            } catch (Exception e) {
                Files.deleteIfExists(file);
                downloads.add(new Download(i + 1, url, null, describe(e)));
            }
            Download last = downloads.get(downloads.size() - 1);
            System.out.println("Download line " + last.line() + ": " + (last.error() == null ? "ok" : last.error()));
        }
        return downloads;
    }

    /** Keeps the file extension from the URL (.png, .gif...), so image readers can recognize the format. */
    static String extension(String url) {
        String path = URI.create(url).getPath();
        int dot = path == null ? -1 : path.lastIndexOf('.');
        if (dot < 0 || path.length() - dot > 6) return ".img";
        return path.substring(dot).toLowerCase(Locale.ROOT);
    }

    // ---- Measurement ----

    static EngineResult runEngine(OcrEngine engine, List<Download> downloads) {
        List<ImageResult> images = new ArrayList<>();
        long initStart = System.nanoTime();
        try {
            engine.init();
        } catch (Throwable t) {
            // Throwable, not Exception: a missing native library is an Error (UnsatisfiedLinkError).
            long initMillis = elapsedMillis(initStart);
            engine.close();
            return new EngineResult(engine.name(), initMillis, describe(t), images, memory());
        }
        long initMillis = elapsedMillis(initStart);

        for (Download d : downloads) {
            if (d.file() == null) continue; // not downloaded: nothing to measure
            long start = System.nanoTime();
            try {
                String text = engine.recognize(d.file());
                images.add(new ImageResult(d, elapsedMillis(start), text.length(), preview(text), null));
            } catch (Throwable t) {
                images.add(new ImageResult(d, elapsedMillis(start), 0, "", describe(t)));
            }
        }
        engine.close();
        return new EngineResult(engine.name(), initMillis, null, images, memory());
    }

    static long elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }

    /**
     * Heap: measured by the JVM, after a GC request.
     * Process RSS (all memory of the process, including native memory that
     * Tesseract allocates outside the heap): read from /proc on Linux only.
     */
    static Memory memory() {
        System.gc();
        Runtime rt = Runtime.getRuntime();
        long mb = 1024 * 1024;
        return new Memory((rt.totalMemory() - rt.freeMemory()) / mb, rt.totalMemory() / mb, processRss());
    }

    static String processRss() {
        Path status = Path.of("/proc/self/status");
        if (!Files.isReadable(status)) return "n/a (Linux only)";
        try (Stream<String> lines = Files.lines(status)) {
            return lines.filter(l -> l.startsWith("VmRSS:"))
                    .map(l -> l.substring("VmRSS:".length()).trim())
                    .findFirst().orElse("n/a");
        } catch (IOException e) {
            return "n/a";
        }
    }

    // ---- Formatting ----

    static String describe(Throwable t) {
        String message = t.getMessage() == null ? "" : ": " + t.getMessage().lines().findFirst().orElse("");
        String s = t.getClass().getSimpleName() + message;
        return s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }

    static String preview(String text) {
        String p = text.length() > PREVIEW_CHARS ? text.substring(0, PREVIEW_CHARS) : text;
        return p.replace("\r", "").replace("\n", "\\n");
    }

    /** Makes a value safe inside a markdown table cell. */
    static String cell(String s) {
        return s == null ? "" : s.replace("|", "\\|").replace("`", "'");
    }

    static String osKey() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return "windows";
        if (os.contains("linux")) return "linux";
        if (os.contains("mac")) return "mac";
        return os.replaceAll("[^a-z0-9]+", "-");
    }

    static String toMarkdown(Path input, int n, Path tessdata, List<Download> downloads, List<EngineResult> results) {
        StringBuilder md = new StringBuilder();
        Runtime rt = Runtime.getRuntime();
        md.append("# OCR comparison results: ").append(osKey()).append("\n\n");
        md.append("Generated by the spike in `spikes/ocr-comparison`. Method: `docs/experiments/ocr-comparison.md`.\n\n");
        md.append("## Environment\n\n");
        md.append("- Date: ").append(ZonedDateTime.now()).append('\n');
        md.append("- OS: ").append(System.getProperty("os.name")).append(' ')
                .append(System.getProperty("os.version")).append(' ').append(System.getProperty("os.arch")).append('\n');
        md.append("- Java: ").append(System.getProperty("java.version")).append(" (")
                .append(System.getProperty("java.vendor")).append(")\n");
        md.append("- CPUs: ").append(rt.availableProcessors())
                .append(", max heap: ").append(rt.maxMemory() / (1024 * 1024)).append(" MB\n");
        md.append("- Input: `").append(input).append("`, N = ").append(n).append('\n');
        md.append("- tessdata: `").append(tessdata).append("`\n\n");

        md.append("## Downloads\n\n| Line | URL | Result |\n|---|---|---|\n");
        for (Download d : downloads) {
            md.append("| ").append(d.line()).append(" | ").append(cell(d.url())).append(" | ")
                    .append(d.error() == null ? "ok" : cell(d.error())).append(" |\n");
        }

        md.append("\n## Summary\n\n");
        md.append("| Engine | Init (ms) | Images OK | Images failed | Total recognition (ms) | Heap used after (MB) | Heap committed (MB) | Process RSS |\n");
        md.append("|---|---|---|---|---|---|---|---|\n");
        for (EngineResult r : results) {
            long ok = r.images().stream().filter(i -> i.error() == null).count();
            long failed = r.images().size() - ok;
            long total = r.images().stream().mapToLong(ImageResult::millis).sum();
            md.append("| ").append(cell(r.name())).append(" | ").append(r.initMillis())
                    .append(r.initError() == null ? "" : " (init failed)")
                    .append(" | ").append(ok).append(" | ").append(failed).append(" | ").append(total)
                    .append(" | ").append(r.memory().heapUsedMb()).append(" | ").append(r.memory().heapCommittedMb())
                    .append(" | ").append(r.memory().processRss()).append(" |\n");
        }
        md.append("\nMemory is measured after each engine finished, in the same JVM, so it is cumulative:"
                + " an engine's native libraries stay loaded for the engines after it."
                + " To measure one engine alone, run with `--engines <name>`.\n");

        for (EngineResult r : results) {
            md.append("\n## ").append(r.name()).append("\n\n");
            md.append("- Init: ").append(r.initMillis()).append(" ms");
            md.append(r.initError() == null ? "\n" : ", failed: `" + cell(r.initError()) + "`\n");
            if (r.initError() != null) continue;
            md.append("\n| Line | Time (ms) | Text length | First ").append(PREVIEW_CHARS).append(" chars | Exception |\n");
            md.append("|---|---|---|---|---|\n");
            for (ImageResult i : r.images()) {
                md.append("| ").append(i.image().line()).append(" | ").append(i.millis()).append(" | ")
                        .append(i.textLength()).append(" | ")
                        .append(i.preview().isEmpty() ? "" : "`" + cell(i.preview()) + "`").append(" | ")
                        .append(i.error() == null ? "" : cell(i.error())).append(" |\n");
            }
        }

        md.append("\n## JAR sizes (each with all of its dependencies)\n\n");
        md.append(jarSizes());
        return md.toString();
    }

    /** Lists the JARs in the folder of the running JAR (dist/). */
    static String jarSizes() {
        try {
            Path self = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (!Files.isRegularFile(self)) return "n/a (not running from a JAR)\n";
            StringBuilder sb = new StringBuilder("| JAR | Size (MB) |\n|---|---|\n");
            try (Stream<Path> jars = Files.list(self.getParent())) {
                for (Path jar : jars.filter(p -> p.toString().endsWith(".jar")).sorted().toList()) {
                    sb.append("| ").append(jar.getFileName()).append(" | ")
                            .append(String.format(Locale.ROOT, "%.1f", Files.size(jar) / (1024.0 * 1024.0)))
                            .append(" |\n");
                }
            }
            return sb.toString();
        } catch (Exception e) {
            return "n/a (" + describe(e) + ")\n";
        }
    }
}
