package dsp.ocr.localapp;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Instances;
import dsp.ocr.common.MissingCredentialsException;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.SettingsLoader;
import dsp.ocr.common.Storage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * The entry point of the cleanup script (0008, "The cleanup script"), a second main class of {@code local-app.jar}:
 * {@code java -cp dist/local-app.jar dsp.ocr.localapp.Cleanup [--yes]}. It reads the settings file and the credentials
 * file as the client does (0009), and gives {@link CleanupRun} the product's scope. Every non-zero status is 1.
 */
public final class Cleanup {
    static final String USAGE = "Usage: java -cp dist/local-app.jar dsp.ocr.localapp.Cleanup [--yes]";
    static final String CONFIRM_IN_ADVANCE = "--yes";

    /** The clients of every region, and the S3 client, which the entry point closes at the end. */
    interface Session extends AutoCloseable {
        List<CleanupRun.Region> regions();

        Storage storage();

        @Override
        void close();
    }

    /** Opens the clients. A seam, so that a local test gives the run fakes. */
    interface SessionFactory {
        Session open(Settings settings);
    }

    private Cleanup() {
    }

    public static void main(String[] args) {
        System.exit(run(args, LocalApplication.SETTINGS_FILE, System.out, System.err, System.in));
    }

    static int run(String[] args, Path settingsFile, PrintStream out, PrintStream err, InputStream in) {
        return run(args, settingsFile, err, () -> AwsClients.requireCredentials(CredentialsSource.CREDENTIALS_FILE),
                Cleanup::open, console(out, in), duration -> sleep(duration));
    }

    /** The same, with the credentials check, the clients, the console and the pause given. Tests call this one. */
    static int run(String[] args, Path settingsFile, PrintStream err, Runnable credentialsCheck, SessionFactory sessions,
                   CleanupRun.Console console, CleanupRun.Pause pause) {
        // The argument first, then the settings, and only then any other work (design D7).
        if (args.length > 1 || (args.length == 1 && !CONFIRM_IN_ADVANCE.equals(args[0]))) {
            err.println("Error: the only argument allowed is " + CONFIRM_IN_ADVANCE);
            err.println(USAGE);
            return 1;
        }
        boolean confirmedInAdvance = args.length == 1;
        Settings settings;
        try {
            settings = SettingsLoader.fromFile(settingsFile);
        } catch (SettingsException e) {
            err.println("Settings error: " + e.getMessage());
            return 1;
        }
        try {
            credentialsCheck.run();
        } catch (MissingCredentialsException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
        try (Session session = sessions.open(settings)) {
            CleanupRun.Scope scope = new CleanupRun.Scope(Instances::system, "dsp-ocr-", settings.s3Bucket(),
                    "dsp-ocr-test-");
            return new CleanupRun(session.regions(), session.storage(), scope, console, pause).run(confirmedInAdvance);
        }
    }

    private static Session open(Settings settings) {
        List<SqsClient> sqsClients = new ArrayList<>();
        List<Ec2Client> ec2Clients = new ArrayList<>();
        List<CleanupRun.Region> regions = new ArrayList<>();
        for (String name : Settings.ALLOWED_REGIONS.stream().sorted().toList()) {
            // The same settings, with the region changed: both regions get the same treatment (0008).
            Settings inRegion = new Settings(name, settings.s3Bucket(), settings.amiId(), settings.managerInstanceType(),
                    settings.workerInstanceType(), settings.instancesGlobalCap());
            SqsClient sqs = AwsClients.sqs(inRegion, CredentialsSource.CREDENTIALS_FILE);
            Ec2Client ec2 = AwsClients.ec2(inRegion, CredentialsSource.CREDENTIALS_FILE);
            sqsClients.add(sqs);
            ec2Clients.add(ec2);
            regions.add(new CleanupRun.Region(name, new Instances(ec2), new Queues(sqs)));
        }
        S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE);
        Storage storage = new Storage(s3);
        return new Session() {
            @Override
            public List<CleanupRun.Region> regions() {
                return regions;
            }

            @Override
            public Storage storage() {
                return storage;
            }

            @Override
            public void close() {
                sqsClients.forEach(SqsClient::close);
                ec2Clients.forEach(Ec2Client::close);
                s3.close();
            }
        };
    }

    /** A console on the output stream and the input stream; the end of the input is "no answer". */
    static CleanupRun.Console console(PrintStream out, InputStream in) {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        return new CleanupRun.Console() {
            @Override
            public void print(String line) {
                out.println(line);
            }

            @Override
            public Optional<String> readLine() {
                try {
                    return Optional.ofNullable(reader.readLine());
                } catch (IOException e) {
                    return Optional.empty();
                }
            }
        };
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
