package dsp.ocr.localapp;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.MissingCredentialsException;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.SettingsLoader;
import dsp.ocr.common.Storage;
import java.io.PrintStream;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Entry point of the local application (the client). It checks the arguments and the settings, checks that there are
 * credentials, creates the AWS clients, and gives the run of the task to {@link TaskRun} (design D1, D11).
 */
public final class LocalApplication {
    private static final Logger LOG = LoggerFactory.getLogger(LocalApplication.class);

    /** Relative to the working directory: the run commands start at the repository root. */
    static final Path SETTINGS_FILE = Path.of("config", "app.properties");

    /** What the run talks to, and the SDK clients behind it, which {@link #close()} closes. */
    interface AwsSession extends AutoCloseable {
        ClientAws aws();

        /** The EC2 side of the run: the managers' tags, the launcher and the JARs (ec2-deployment). */
        ClientEc2 ec2();

        @Override
        void close();
    }

    /** Opens the session from the settings. A seam, so that a local test gives the run fakes (design D1). */
    @FunctionalInterface
    interface SessionFactory {
        AwsSession open(Settings settings);
    }

    private LocalApplication() {
    }

    public static void main(String[] args) {
        System.exit(run(args, SETTINGS_FILE, System.err));
    }

    /** Returns the exit status: 0 on success, 1 on any failure. */
    static int run(String[] args, Path settingsFile, PrintStream err) {
        return run(args, settingsFile, err, () -> AwsClients.requireCredentials(CredentialsSource.CREDENTIALS_FILE),
                LocalApplication::openAws, Sleeper.THREAD, RunLog.SLF4J);
    }

    /** The same, with the credentials check, the AWS session, the pause and the log given. Tests call this one. */
    static int run(String[] args, Path settingsFile, PrintStream err, Runnable credentialsCheck,
                   SessionFactory sessions, Sleeper sleeper, RunLog runLog) {
        // Arguments first, then settings, and only then any other work (spec local-application).
        LocalAppArguments arguments;
        try {
            arguments = LocalAppArguments.parse(args);
        } catch (LocalAppArguments.ArgumentException e) {
            err.println("Error: " + e.getMessage());
            err.println(LocalAppArguments.USAGE);
            return 1;
        }
        Settings settings;
        try {
            settings = SettingsLoader.fromFile(settingsFile);
        } catch (SettingsException e) {
            err.println("Settings error: " + e.getMessage());
            return 1;
        }
        LOG.info("arguments: {}", arguments);
        LOG.info("settings: {}", settings);
        // No credentials: nothing is created and terminate is not tried (0009, "No credentials at the client's startup").
        try {
            credentialsCheck.run();
        } catch (MissingCredentialsException e) {
            err.println("Error: " + e.getMessage());
            return 1;
        }
        try (AwsSession session = sessions.open(settings)) {
            return new TaskRun(arguments, session.aws(), session.ec2(), UUID.randomUUID(), sleeper, err, runLog).run();
        }
    }

    private static AwsSession openAws(Settings settings) {
        SqsClient sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
        S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE);
        Ec2Client ec2Client = AwsClients.ec2(settings, CredentialsSource.CREDENTIALS_FILE);
        Storage storage = new Storage(s3);
        ClientAws aws = new ClientAws(new Queues(sqs), storage, QueueNames.SYSTEM, settings.s3Bucket(),
                settings.awsRegion());
        Instances instances = new Instances(ec2Client);
        ClientEc2 ec2 = new ClientEc2(instances, new Launcher(ec2Client, instances, settings, Map.of()),
                new JarUpload(storage, settings.s3Bucket(), ownFolder()), settings, Clock.systemUTC());
        return new AwsSession() {
            @Override
            public ClientAws aws() {
                return aws;
            }

            @Override
            public ClientEc2 ec2() {
                return ec2;
            }

            @Override
            public void close() {
                sqs.close();
                s3.close();
                ec2Client.close();
            }
        };
    }

    /**
     * The folder of the client's own JAR, where {@code manager.jar} and {@code worker.jar} are (0009, "Uploading the JARs").
     * Run as {@code java -jar dist/local-app.jar}, it is {@code dist/}. Run from the classes of the build it is a folder that
     * has no JARs, and the upload then fails with a message that names it.
     */
    static Path ownFolder() {
        try {
            Path location = Path.of(LocalApplication.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.isDirectory(location) ? location : location.getParent();
        } catch (URISyntaxException e) {
            throw new IllegalStateException("cannot find the folder of the client's JAR", e);
        }
    }
}
