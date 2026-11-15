package dsp.ocr.worker;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.Instances;
import dsp.ocr.common.MissingCredentialsException;
import dsp.ocr.common.PeriodicTask;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.Storage;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.ec2.Ec2Client;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Entry point of a worker. Its settings come from its command-line arguments, never from a file (design D7 of
 * worker-ocr-local). {@link #run} is the startup (design D2), the threads (D4) and the end (D6).
 */
public final class Worker {
    private static final Logger LOG = LoggerFactory.getLogger(Worker.class);

    /**
     * The number of processing threads, each with its own OCR engine (0021). 2 is a starting value, not measured: the
     * memory of 2 engines against the instance types {@code nano} and {@code micro} is measured in ec2-deployment (P1
     * of worker-loop), which may change this constant.
     */
    static final int PROCESSING_THREADS = 2;
    /** The visibility timeout that the extender sets, every {@link #EXTEND_INTERVAL} (0007). */
    static final int VISIBILITY_TIMEOUT_SECONDS = 60;
    static final Duration EXTEND_INTERVAL = Duration.ofSeconds(20);
    /** The longest a message is extended; after it the message returns to the queue by its timeout (0021). */
    static final Duration PROCESSING_LIMIT = Duration.ofMinutes(5);
    /** How long the end of the worker waits for a processing thread that was interrupted. */
    static final Duration THREAD_END_WAIT = Duration.ofSeconds(5);
    /** The watch on the manager's heartbeat reads its instance this often: the interval of the heartbeat itself (0008). */
    static final Duration WATCH_INTERVAL = Duration.ofSeconds(30);

    private Worker() {
    }

    /**
     * Everything that a test replaces: the check of the credentials, the SDK clients (the EC2 client only for a worker that
     * runs on EC2), the OCR engines, the pause after a failed receive, the log and the times of the extender and of the watch. {@link #production()} is what {@code main} uses.
     */
    record Environment(Consumer<CredentialsSource> credentialsCheck,
                       BiFunction<Settings, CredentialsSource, SqsClient> sqsFactory,
                       BiFunction<Settings, CredentialsSource, S3Client> s3Factory,
                       BiFunction<Settings, CredentialsSource, Ec2Client> ec2Factory,
                       Function<Path, Engine> engineFactory,
                       Sleeper sleeper, WorkerLog log,
                       Duration extendInterval, int visibilityTimeoutSeconds, Duration processingLimit,
                       Duration watchInterval) {
        static Environment production() {
            return new Environment(AwsClients::requireCredentials, AwsClients::sqs, AwsClients::s3, AwsClients::ec2,
                    TesseractEngine::new, Sleeper.THREAD, WorkerLog.of(LOG), EXTEND_INTERVAL, VISIBILITY_TIMEOUT_SECONDS,
                    PROCESSING_LIMIT, WATCH_INTERVAL);
        }
    }

    public static void main(String[] args) {
        System.exit(run(args, System.err));
    }

    /** Returns the exit status: 0 never happens in a running worker; 1 on a settings, startup or stop error. */
    static int run(String[] args, PrintStream err) {
        return run(args, err, Environment.production());
    }

    static int run(String[] args, PrintStream err, Environment environment) {
        WorkerArguments arguments;
        try {
            arguments = WorkerArguments.parse(args);
        } catch (SettingsException e) {
            err.println("Settings error: " + e.getMessage());
            return 1;
        }
        LOG.info("settings: {}, ocr.tessdata: {}, credentials: {}", arguments.settings(), arguments.tessdata(),
                arguments.credentials());

        // Design D2: every check that needs no network comes first; the engines, the slowest step, come after the credentials.
        Path data = arguments.tessdata().resolve("eng.traineddata");
        if (!Files.isRegularFile(data)) {
            err.println("OCR error: eng.traineddata not found in the folder " + arguments.tessdata() + " (ocr.tessdata)");
            return 1;
        }
        try {
            environment.credentialsCheck().accept(arguments.credentials());
        } catch (MissingCredentialsException e) {
            err.println("Credentials error (" + describe(arguments.credentials()) + "): " + e.getMessage());
            return 1;
        }
        try (SqsClient sqs = environment.sqsFactory().apply(arguments.settings(), arguments.credentials());
             S3Client s3 = environment.s3Factory().apply(arguments.settings(), arguments.credentials());
             // A local worker has no manager to watch, and makes no call to EC2 (0008).
             Ec2Client ec2 = arguments.location() == WorkerArguments.Location.EC2
                     ? environment.ec2Factory().apply(arguments.settings(), arguments.credentials()) : null) {
            return runWithClients(arguments, err, environment, sqs, s3, ec2);
        }
    }

    private static int runWithClients(WorkerArguments arguments, PrintStream err, Environment environment,
                                      SqsClient sqs, S3Client s3, Ec2Client ec2) {
        List<Engine> engines = new ArrayList<>();
        try {
            for (int i = 0; i < PROCESSING_THREADS; i++) {
                engines.add(environment.engineFactory().apply(arguments.tessdata()));
            }
        } catch (RuntimeException | LinkageError e) {
            engines.forEach(Engine::close);
            err.println("OCR error: " + e.getMessage());
            return 1;
        }
        LOG.info("{} OCR engines initialized", engines.size());

        WorkerLog log = environment.log();
        Queues queues = new Queues(sqs);
        Storage storage = new Storage(s3);
        ImageDownloader downloader = new ImageDownloader();
        WorkerStop stop = new WorkerStop();
        Extender extender = new Extender(queues, stop, log, environment.extendInterval(),
                environment.visibilityTimeoutSeconds(), environment.processingLimit());

        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < engines.size(); i++) {
            ImageProcessor processor = new ImageProcessor(downloader, engines.get(i), log);
            ImageTaskHandler handler = new ImageTaskHandler(queues, storage, arguments.settings().s3Bucket(),
                    arguments.workerQueueUrl(), arguments.resultsQueueUrl(), processor::process, processor::lastTimes, extender, stop, log);
            Thread thread = new Thread(new ProcessingLoop(queues, arguments.workerQueueUrl(), handler, stop,
                    environment.sleeper(), log), "processing-" + (i + 1));
            thread.setDaemon(true);
            threads.add(thread);
        }
        threads.forEach(Thread::start);
        log.info("worker started: " + threads.size() + " processing threads, worker queue " + arguments.workerQueueUrl());

        // On EC2 only: one thread reads the manager's instance every 30 seconds. A dead manager stops the worker first, so
        // that no thread sends anything more; its queues are deleted after the threads have ended (0008).
        AtomicBoolean managerDead = new AtomicBoolean();
        PeriodicTask watch = null;
        if (ec2 != null) {
            ManagerWatch round = new ManagerWatch(new Instances(ec2), arguments.managerInstance(), reason -> {
                managerDead.set(true);
                stop.stop("its manager is dead: " + reason);
            });
            watch = new PeriodicTask("watch", environment.watchInterval(), round, "EC2", log, stop);
            watch.start();
        }

        try {
            stop.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop.stop("the worker's main thread was interrupted");
        }
        int status = end(stop, log, threads, engines, extender);
        if (watch != null) {
            watch.close();
        }
        if (managerDead.get()) {
            // Only the manager's two queues, never anything in S3: another manager reprocesses the task in the same folder (0008).
            deleteQueue(queues, arguments.workerQueueUrl(), "worker queue", log);
            deleteQueue(queues, arguments.resultsQueueUrl(), "results queue", log);
        }
        return status;
    }

    /** An error on deleting a queue that has already been deleted is ignored (0008); any other is logged. */
    private static void deleteQueue(Queues queues, String url, String what, WorkerLog log) {
        try {
            queues.deleteQueue(url);
        } catch (Throwable e) {
            if (AwsErrors.isQueueMissing(e)) {
                return;
            }
            log.error("deleting the " + what + " of the dead manager failed; the cleanup script removes it", e);
        }
    }

    /** The end of design D6: one message by the reason, the threads interrupted and awaited, the extender shut down. */
    private static int end(WorkerStop stop, WorkerLog log, List<Thread> threads, List<Engine> engines, Extender extender) {
        log.error("the worker stops: " + stop.reason());
        threads.forEach(Thread::interrupt);
        long deadline = System.nanoTime() + THREAD_END_WAIT.toNanos();
        for (Thread thread : threads) {
            try {
                thread.join(Math.max(1, (deadline - System.nanoTime()) / 1_000_000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        extender.close();
        for (int i = 0; i < threads.size(); i++) {
            if (threads.get(i).isAlive()) {
                // A thread stuck in native OCR may never return, and its engine must not be closed under it (design D6).
                log.error("thread " + threads.get(i).getName() + " did not end; its engine is left to the end of the process");
            } else {
                engines.get(i).close();
            }
        }
        return 1;
    }

    private static String describe(CredentialsSource source) {
        return switch (source) {
            case CREDENTIALS_FILE -> "credentials=profile, the credentials file";
            case INSTANCE_PROFILE -> "credentials=instance, the instance profile";
        };
    }
}
