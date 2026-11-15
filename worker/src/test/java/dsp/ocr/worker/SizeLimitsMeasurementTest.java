package dsp.ocr.worker;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/**
 * Task 8.1 of ec2-deployment (0013, "Measuring the size limits"): the size limits of an image, measured on the student's
 * computer with the worker's {@link TestServer} serving generated images at each limit, and the sample's own images for
 * comparison. It runs ONLY ON REQUEST, so it is skipped by {@code mvnw.cmd clean verify}:
 *
 * <pre>mvnw.cmd test -pl worker -Dtest=SizeLimitsMeasurementTest -Dmeasure.limits=true</pre>
 *
 * <p>Each case runs in a JVM of its own (the {@link Child}), as the worker's process would: it initializes one OCR engine,
 * processes the image with the real {@link ImageProcessor} (real download, real Tesseract), and reports the outcome, the
 * time of the download and of the OCR, and the memory of the process: the committed memory of the process (Windows: its
 * private bytes) after the engine is ready and the largest value while the image is processed. Every case is run twice,
 * since the times vary between runs. The numbers are printed; the record is in {@code docs/experiments/ec2-measurement.md}.
 * A limitation of 0013: this is the student's computer, not the instance type that runs the worker.
 */
@EnabledIfSystemProperty(named = "measure.limits", matches = "true")
class SizeLimitsMeasurementTest {
    private static final int RUNS = 2;
    private static final long TEN_MB = 10L * 1024 * 1024;

    private record Case(String label, byte[] image, List<String> links) {
    }

    @Test
    void measureTheSizeLimits() throws Exception {
        Path tessdata = Tessdata.folderOrSkip();
        Path repo = tessdata.getParent();
        List<Case> cases = new ArrayList<>();
        cases.add(new Case("text image 600x200 (about a sample image)", TestImages.text("HELLO"), null));
        byte[] under = noise(3200, 3200);
        byte[] over = noise(3300, 3300);
        System.out.println("MEASURE the files: under the limit " + under.length + " bytes, over the limit " + over.length
                + " bytes, the limit " + TEN_MB + " bytes");
        if (under.length >= TEN_MB || over.length <= TEN_MB) {
            throw new AssertionError("the generated files are not on the two sides of 10 MB");
        }
        cases.add(new Case("noise PNG 3200x3200, " + under.length + " bytes (just under 10 MB)", under, null));
        cases.add(new Case("noise PNG 3300x3300, " + over.length + " bytes (over 10 MB)", over, null));
        cases.add(new Case("text on 5000x5000 = 25,000,000 pixels (at the limit)", textOn(5000, 5000), null));
        cases.add(new Case("text on 5001x5000 = 25,005,000 pixels (over the limit)", textOn(5001, 5000), null));
        List<String> links = Files.readAllLines(repo.resolve("samples").resolve("input-example.txt")).stream()
                .map(String::strip).filter(l -> !l.isEmpty()).toList();
        cases.add(new Case("the sample's own " + links.size() + " links (internet)", null, links));

        for (Case c : cases) {
            for (int run = 1; run <= RUNS; run++) {
                measure(c, run, tessdata);
            }
        }
    }

    private void measure(Case c, int run, Path tessdata) throws Exception {
        List<String> urls = new ArrayList<>();
        TestServer server = null;
        try {
            if (c.image() != null) {
                server = new TestServer(c.image());
                urls.add(server.url("/image.png"));
            } else {
                urls.addAll(c.links());
            }
            List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                    Child.class.getName(), tessdata.toString()));
            command.addAll(urls);
            Process child = new ProcessBuilder(command).redirectErrorStream(true).start();
            List<String> results = new ArrayList<>();
            String memory = "(no memory line)";
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("RESULT\t")) {
                        results.add(line);
                    } else if (line.startsWith("MEM\t")) {
                        memory = line;
                    }
                }
            }
            child.waitFor();
            System.out.println("MEASURE case: " + c.label() + " | run " + run + " of " + RUNS + " | " + memory.replace('\t', ' '));
            for (String line : results) {
                System.out.println("MEASURE   " + line.substring("RESULT\t".length()).replace('\t', ' '));
            }
        } finally {
            if (server != null) {
                server.close();
            }
        }
    }

    // ---- the generated images

    /** Random gray pixels: a PNG that cannot be compressed, so its size is its pixels. */
    private static byte[] noise(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        byte[] pixels = ((java.awt.image.DataBufferByte) image.getRaster().getDataBuffer()).getData();
        new Random(42).nextBytes(pixels);
        return png(image);
    }

    /** White with some large black text, so that Tesseract has work to do; small as a file. */
    private static byte[] textOn(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, width, height);
        g.setColor(Color.BLACK);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 300));
        for (int y = 400; y < height - 200; y += 800) {
            g.drawString("HELLO WORLD", 200, y);
        }
        g.dispose();
        return png(image);
    }

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    /**
     * The worker's processing of the given links in a fresh JVM: one engine, the real downloader, the real recognizer.
     * Prints {@code RESULT} lines (link or label, outcome, download ms, ocr ms) and a {@code MEM} line (megabytes).
     */
    public static final class Child {
        public static void main(String[] args) throws Exception {
            var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
            AtomicLong peak = new AtomicLong();
            Thread sampler = new Thread(() -> {
                while (true) {
                    peak.accumulateAndGet(os.getCommittedVirtualMemorySize(), Math::max);
                    try {
                        Thread.sleep(5);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
            sampler.setDaemon(true);
            sampler.start();
            try (TesseractEngine engine = new TesseractEngine(Path.of(args[0]))) {
                ImageProcessor processor = new ImageProcessor(new ImageDownloader(), engine);
                long baseline = os.getCommittedVirtualMemorySize();
                peak.set(baseline);
                for (int i = 1; i < args.length; i++) {
                    ImageOutcome outcome = processor.process(args[i]);
                    ImageTimes times = processor.lastTimes();
                    String what = outcome instanceof ImageOutcome.Success s ? "success (" + s.text().strip().length() + " characters)"
                            : outcome.toString();
                    String link = args[i].startsWith("http://127.0.0.1") ? "generated image" : args[i];
                    System.out.println("RESULT\t" + link + "\t" + what + "\tdownload " + times.downloadMillis() + " ms\t"
                            + (times.ocrMillis() < 0 ? "no ocr" : "ocr " + times.ocrMillis() + " ms"));
                }
                long after = peak.get();
                System.out.println("MEM\tafter the engine is ready " + baseline / (1024 * 1024) + " MB\tlargest during the images "
                        + after / (1024 * 1024) + " MB\tadded " + (after - baseline) / (1024 * 1024) + " MB");
            }
            System.exit(0);
        }
    }
}
