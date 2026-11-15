package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.AwsTestRun;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Ec2TestRun;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.OcrResult;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsLoader;
import dsp.ocr.common.Storage;
import dsp.ocr.common.UserData;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.ec2.Ec2Client;

/**
 * Tasks 8.2 and 8.3 of ec2-deployment (D11, P3; 0007, 0013, 0021, 0024): the measurement of ONE worker on ONE instance of the
 * type in {@code -Dmeasure.type} ({@code t3.micro} or {@code t3.small}), in standard credit mode, under
 * {@code /usr/bin/time -v}. ONE INSTANCE per invocation, so the student's rule "one instance at a time" is kept by running
 * the invocations one after the other. It does nothing without {@code -Dmeasure.type}.
 *
 * <p>The worker runs the real {@code worker.jar} (uploaded from {@code dist/} first, so the measurement is of the current
 * code) with a worker queue and a results queue of the test's prefix (no manager). The queue gets the image tasks of the
 * sample's links, three rounds, and in every round the image of 25 million pixels; with {@code -Dmeasure.big=true} also the
 * image just under 10 MB, once. The two large images are not public: the test uploads them to a private folder of the bucket
 * ({@code measurement/<run>/}, deleted at the end), user-data downloads them with the instance profile and serves them on
 * {@code 127.0.0.1:8000} of the instance itself, so the links in the messages carry no credential (0013). The time per image
 * is read from the line per image of the worker's log, the memory from {@code time -v}, both from the log in S3.
 *
 * <p>Safety (rules 1-5, D9): refuses if any instance in the region is not terminated; the instance carries the run's tag, is
 * terminated (never stopped) in a {@code finally}, and the run ends with the leftovers check in both regions. A hard limit
 * of 25 minutes. Run: {@code mvnw.cmd -Paws-tests verify -pl local-app -Dtest=WorkerMeasurementAwsTest -Dmeasure.type=t3.micro
 * -Dmeasure.big=false}.
 */
@Disabled("The measurement was done and is recorded in docs/experiments/ec2-measurement.md (ec2-deployment, tasks 8.2 and 8.3). "
        + "Since scaling-and-lifecycle a worker on EC2 watches its manager's instance and ends when it is gone, and this test runs a "
        + "worker with no manager, so it cannot be run again as it is.")
@Tag("aws")
class WorkerMeasurementAwsTest {
    /**
     * The measurement runs a worker with no manager. Since scaling-and-lifecycle a worker on EC2 watches its manager's
     * instance and ends when it is gone, so this test cannot be run again as it is: the placeholder is only here so that it
     * compiles. A rerun needs a decision (see the report of task 2.1).
     */
    private static final String MEASUREMENT_HAS_NO_MANAGER = "i-00000000000000000";

    private static final Duration LIMIT = Duration.ofMinutes(25);
    private static final int ROUNDS = 3;
    private static final Pattern IMAGE_LINE = Pattern.compile(
            "image ([0-9a-f-]{36}) line (\\d+): (success|permanent error|transient error), download (\\d+) ms, (ocr (\\d+) ms|no ocr)");

    @TempDir
    Path dir;

    private final Instant start = Instant.now();

    @Test
    void measureOneWorkerOnOneInstance() throws Exception {
        String type = System.getProperty("measure.type");
        Assumptions.assumeTrue(type != null && !type.isEmpty(), "set -Dmeasure.type=t3.micro or t3.small to run this measurement");
        boolean big = Boolean.parseBoolean(System.getProperty("measure.big", "false"));
        assertTrue(type.equals("t3.micro") || type.equals("t3.small"), "the types of the measurement: " + type);
        assertTrue(!big || type.equals("t3.small"), "the 10 MB image runs only on t3.small, by the student's decision");

        Path settingsFile = Path.of(System.getProperty("settings.file"));
        Path repo = settingsFile.getParent().getParent();
        Settings fromFile = SettingsLoader.fromFile(settingsFile);
        Settings settings = new Settings(fromFile.awsRegion(), fromFile.s3Bucket(), fromFile.amiId(),
                fromFile.managerInstanceType(), type, 4);
        String runId = "m3-" + UUID.randomUUID().toString().substring(0, 8);

        try (Ec2TestRun ec2Run = Ec2TestRun.create(runId);
             AwsTestRun awsRun = AwsTestRun.create();
             Ec2Client ec2 = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE)) {
            Instances instances = new Instances(ec2);
            Storage storage = awsRun.storage();
            String folder = "measurement/" + runId + "/";
            say("runId=" + runId + " type=" + type + " big=" + big + " ami=" + settings.amiId());
            ec2Run.checkBeforeLaunch(1); // rule 1: nothing else is running in the region
            UUID task = UUID.randomUUID(); // the worker uploads the texts of the images to tasks/<task>/texts/
            try {
                measure(repo, settings, type, big, runId, folder, ec2Run, awsRun, instances, storage, ec2, task);
            } finally {
                storage.deleteFolder(settings.s3Bucket(), folder);
                storage.deleteFolder(settings.s3Bucket(), "tasks/" + task + "/"); // nothing of the measurement is left in tasks/
            }
        }
    }

    private void measure(Path repo, Settings settings, String type, boolean big, String runId, String folder, Ec2TestRun ec2Run,
                         AwsTestRun awsRun, Instances instances, Storage storage, Ec2Client ec2, UUID task) throws Exception {
        // ---- the current worker.jar of dist/ is in S3 (the measurement is of the corrected code)
        List<String> uploaded = new JarUpload(storage, settings.s3Bucket(), repo.resolve("dist")).uploadIfNeeded();
        say("uploaded to jars/: " + uploaded + " (the jars that differ from dist/)");

        // ---- the two large images, private in S3 under this run's folder
        Path pixels = Files.write(dir.resolve("25mp.png"), textOn(5000, 5000));
        storage.upload(new S3Location(settings.s3Bucket(), folder + "25mp.png"), pixels);
        say("25 million pixels: 5000x5000, " + Files.size(pixels) + " bytes");
        if (big) {
            Path noise = Files.write(dir.resolve("10mb.png"), noise(3200, 3200));
            storage.upload(new S3Location(settings.s3Bucket(), folder + "10mb.png"), noise);
            say("just under 10 MB: 3200x3200 noise, " + Files.size(noise) + " bytes");
        }

        // ---- the queues of the test, filled with the image tasks
        String workerQueue = awsRun.createWorkerQueue();
        String resultsQueue = awsRun.createResultsQueue();
        List<String> sample = Files.readAllLines(repo.resolve("samples").resolve("input-example.txt")).stream()
                .map(String::strip).filter(l -> !l.isEmpty()).toList();
        int sent = 0;
        if (big) {
            awsRun.queues().send(workerQueue, new ImageTask(task, 2000, "http://127.0.0.1:8000/10mb.png"));
            sent++;
        }
        for (int round = 1; round <= ROUNDS; round++) {
            for (int i = 0; i < sample.size(); i++) {
                awsRun.queues().send(workerQueue, new ImageTask(task, round * 100 + i + 1, sample.get(i)));
                sent++;
            }
            awsRun.queues().send(workerQueue, new ImageTask(task, 1000 + round, "http://127.0.0.1:8000/25mp.png"));
            sent++;
        }
        say("sent " + sent + " image tasks to " + type + "'s queue (" + ROUNDS + " rounds of " + sample.size() + " sample links, "
                + ROUNDS + " x 25 MP" + (big ? ", 1 x 10 MB" : "") + ")");

        // ---- the worker: the real script, under time -v, with the local server of the two large images in front of it
        String script = UserData.forWorker(settings, workerQueue, resultsQueue, MEASUREMENT_HAS_NO_MANAGER, true);
        String bucket = settings.s3Bucket();
        String serve = "mkdir -p /srv/measure\n"
                + "aws s3 cp s3://" + bucket + "/" + folder + " /srv/measure/ --recursive --region " + settings.awsRegion() + "\n"
                + "(cd /srv/measure && nohup python3 -m http.server 8000 --bind 127.0.0.1 > /var/log/measure-http.log 2>&1 &)\n"
                + "sleep 2\n"
                // The log is uploaded every 30 seconds while the worker runs, to the key that user-data uses at the end, so that
                // there is a log also when the instance is ended from outside (the run of t3.small with 10 MB left none).
                + "LIVE_TOKEN=$(curl -s -X PUT \"http://169.254.169.254/latest/api/token\" -H \"X-aws-ec2-metadata-token-ttl-seconds: 600\")\n"
                + "LIVE_ID=$(curl -s -H \"X-aws-ec2-metadata-token: $LIVE_TOKEN\" http://169.254.169.254/latest/meta-data/instance-id)\n"
                + "(while true; do sleep 30; aws s3 cp /var/log/dsp-ocr/worker.log s3://" + bucket + "/logs/worker-$LIVE_ID.log --region "
                + settings.awsRegion() + " > /dev/null 2>&1; done) &\n";
        int firstLine = script.indexOf('\n') + 1;
        script = script.substring(0, firstLine) + serve + script.substring(firstLine);
        Launcher launcher = new Launcher(ec2, instances, settings, ec2Run.tags());
        String id = launcher.launch(type, Launcher.CreditMode.STANDARD, Map.of(Instances.NAME, "dsp-ocr measurement worker"), script);
        Instances.Found launched = instances.withTag(Instances.TEST_RUN, List.of(runId), false).get(0);
        say("launched " + id + " (" + type + ") at " + launched.launchTime() + "; the only instance of the run");

        // ---- the results: every task ends with one result
        int received = 0;
        Instant lastProgress = Instant.now();
        while (received < sent) {
            checkLimit(id, instances);
            var message = awsRun.queues().receive(resultsQueue, OcrResult.class);
            if (message.isPresent()) {
                awsRun.queues().delete(resultsQueue, message.get().receiptHandle());
                received++;
                lastProgress = Instant.now();
            } else if (Duration.between(lastProgress, Instant.now()).toMinutes() >= 12) {
                throw new AssertionError("no result for 12 minutes: " + received + " of " + sent + " (the worker may have died)");
            }
        }
        say(received + " of " + sent + " results received, " + Duration.between(launched.launchTime(), Instant.now()).toSeconds()
                + " s after the launch");

        // ---- the end of the worker: its queues are deleted, so its next receive fails and it exits by itself
        awsRun.queues().deleteQueue(workerQueue);
        awsRun.queues().deleteQueue(resultsQueue);
        long deadline = System.nanoTime() + Duration.ofMinutes(8).toNanos();
        String state = "";
        while (!state.equals("terminated") && System.nanoTime() < deadline) {
            state = instances.withTag(Instances.TEST_RUN, List.of(runId), true).get(0).state();
            Thread.sleep(3_000);
        }
        say("the instance is " + state + " (by itself: nothing of the test ended it)");
        assertEquals("terminated", state, "the worker was not terminated by itself in 8 minutes");

        // ---- the log
        String log = new String(storage.readBytes(new S3Location(settings.s3Bucket(), "logs/worker-" + id + ".log"))
                .orElseThrow(() -> new AssertionError("no log of the worker")), StandardCharsets.UTF_8);
        say("===== logs/worker-" + id + ".log =====\n" + log + "===== end =====");
        summarize(log, type);
    }


    // ---- the numbers

    private static void summarize(String log, String type) {
        Matcher m = IMAGE_LINE.matcher(log);
        List<String> large = new ArrayList<>();
        int lines = 0;
        long downloadSum = 0;
        long ocrSum = 0;
        int ocrCount = 0;
        while (m.find()) {
            lines++;
            int line = Integer.parseInt(m.group(2));
            long download = Long.parseLong(m.group(4));
            downloadSum += download;
            if (m.group(6) != null) {
                ocrSum += Long.parseLong(m.group(6));
                ocrCount++;
            }
            if (line >= 1000) {
                large.add((line == 2000 ? "10 MB " : "25 MP ") + "line " + line + ": " + m.group(3) + ", download " + download + " ms, "
                        + m.group(5));
            }
        }
        say("SUMMARY " + type + ": " + lines + " image lines; mean download " + (lines == 0 ? 0 : downloadSum / lines) + " ms; mean ocr "
                + (ocrCount == 0 ? 0 : ocrSum / ocrCount) + " ms over " + ocrCount + " images with OCR");
        large.forEach(l -> say("SUMMARY large image: " + l));
        for (String key : List.of("Maximum resident set size (kbytes)", "Elapsed (wall clock) time", "Exit status", "Command being timed")) {
            for (String line : log.split("\n")) {
                if (line.contains(key)) {
                    say("SUMMARY time -v: " + line.strip());
                }
            }
        }
        assertTrue(log.contains("Maximum resident set size"), "no time -v output in the log: the process did not end normally");
    }

    private void checkLimit(String id, Instances instances) {
        if (Duration.between(start, Instant.now()).compareTo(LIMIT) > 0) {
            throw new AssertionError("STOPPED: more than 25 minutes. Not terminated: " + instances.notTerminated());
        }
    }

    // ---- the generated images (the same as in SizeLimitsMeasurementTest)

    private static byte[] noise(int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        byte[] pixels = ((java.awt.image.DataBufferByte) image.getRaster().getDataBuffer()).getData();
        new Random(42).nextBytes(pixels);
        return png(image);
    }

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

    private static void say(String text) {
        System.out.println("WorkerMeasurementAwsTest: " + text);
    }
}
