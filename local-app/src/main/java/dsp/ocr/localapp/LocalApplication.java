package dsp.ocr.localapp;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.MissingCredentialsException;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.SettingsLoader;
import dsp.ocr.common.Storage;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
            return new TaskRun(arguments, session.aws(), UUID.randomUUID(), sleeper, err, runLog).run();
        }
    }

    private static AwsSession openAws(Settings settings) {
        SqsClient sqs = AwsClients.sqs(settings, CredentialsSource.CREDENTIALS_FILE);
        S3Client s3 = AwsClients.s3(settings, CredentialsSource.CREDENTIALS_FILE);
        ClientAws aws = new ClientAws(new Queues(sqs), new Storage(s3), QueueNames.SYSTEM, settings.s3Bucket(),
                settings.awsRegion());
        return new AwsSession() {
            @Override
            public ClientAws aws() {
                return aws;
            }

            @Override
            public void close() {
                sqs.close();
                s3.close();
            }
        };
    }
}
