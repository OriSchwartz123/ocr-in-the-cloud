package dsp.ocr.manager;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Extender;
import dsp.ocr.common.Log;
import dsp.ocr.common.MissingCredentialsException;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.Storage;
import java.io.PrintStream;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Entry point of the manager. Its settings come from its command-line arguments, never from a file. {@link #run} is the
 * startup (design D2), the threads (D3) and the end (D11): a failure that will not change ends it with status 1, and a
 * {@code terminate} sent after its launch ends it with status 0 once its tasks are done (0008, 0022, P1 of manager-core).
 */
public final class Manager {
    private static final Logger LOG = LoggerFactory.getLogger(Manager.class);

    /** The visibility timeout that the extender sets on a task message, every {@link #EXTEND_INTERVAL} (0007). */
    static final int VISIBILITY_TIMEOUT_SECONDS = 60;
    static final Duration EXTEND_INTERVAL = Duration.ofSeconds(20);
    /** The wait before the next try of a summary file or a done message that failed (0022). */
    static final Duration RETRY_DELAY = Duration.ofSeconds(20);
    /** How long the end of the manager waits for a thread that was interrupted. */
    static final Duration THREAD_END_WAIT = Duration.ofSeconds(5);

    private Manager() {
    }

    /**
     * Everything that a test replaces: the check of the credentials, the SDK clients, the names of the queues, the
     * manager ID, the launch time, the pause after a failed receive, the log and the times of the extender and of the
     * tries again. {@link #production()} is what {@code main} uses.
     */
    record Environment(Consumer<CredentialsSource> credentialsCheck,
                       BiFunction<Settings, CredentialsSource, SqsClient> sqsFactory,
                       BiFunction<Settings, CredentialsSource, S3Client> s3Factory,
                       QueueNames queueNames, Supplier<UUID> managerIds, LaunchTime launchTime,
                       Sleeper sleeper, Log log,
                       Duration extendInterval, int visibilityTimeoutSeconds, Duration retryDelay) {
        static Environment production() {
            return new Environment(AwsClients::requireCredentials, AwsClients::sqs, AwsClients::s3, QueueNames.SYSTEM,
                    UUID::randomUUID, LaunchTime.startOfTheProcess(), Sleeper.THREAD, Log.of(LOG),
                    EXTEND_INTERVAL, VISIBILITY_TIMEOUT_SECONDS, RETRY_DELAY);
        }
    }

    public static void main(String[] args) {
        System.exit(run(args, System.err));
    }

    /** Returns the exit status: 1 on a settings, startup or stop error; 0 only after a shutdown on {@code terminate}. */
    static int run(String[] args, PrintStream err) {
        return run(args, err, Environment.production());
    }

    static int run(String[] args, PrintStream err, Environment environment) {
        ManagerArguments arguments;
        try {
            arguments = ManagerArguments.parse(args);
        } catch (SettingsException e) {
            err.println("Settings error: " + e.getMessage());
            return 1;
        }
        LOG.info("settings: {}, credentials: {}, manager.clients.n: {}, worker.files.n: {}", arguments.settings(),
                arguments.credentials(), arguments.managerClientsN(), arguments.workerFilesN());

        try {
            environment.credentialsCheck().accept(arguments.credentials());
        } catch (MissingCredentialsException e) {
            err.println("Credentials error (" + describe(arguments.credentials()) + "): " + e.getMessage());
            return 1;
        }
        try (SqsClient sqs = environment.sqsFactory().apply(arguments.settings(), arguments.credentials());
             S3Client s3 = environment.s3Factory().apply(arguments.settings(), arguments.credentials())) {
            return runWithClients(arguments, err, environment, sqs, s3);
        }
    }

    private static int runWithClients(ManagerArguments arguments, PrintStream err, Environment environment,
                                      SqsClient sqs, S3Client s3) {
        Log log = environment.log();
        // A message that fails to decode is logged through the manager's log (0012).
        Queues queues = new Queues(sqs, log::error);
        Storage storage = new Storage(s3);
        UUID managerId = environment.managerIds().get();
        QueueNames names = environment.queueNames();

        String inputQueueUrl;
        String workerQueueUrl;
        String resultsQueueUrl;
        try {
            // The shared input queue is created if it does not exist, as the client does (0022); the manager's own queues
            // before any worker could be launched, since the workers get their URLs at launch (0001).
            inputQueueUrl = queues.createInputQueue(names);
            workerQueueUrl = queues.createWorkerQueue(names.worker(managerId));
            resultsQueueUrl = queues.createQueue(names.results(managerId));
        } catch (Throwable e) {
            log.error("startup failed: creating the queues failed", e);
            err.println("Startup error: creating the queues failed: " + e.getMessage());
            return 1;
        }
        log.info("manager " + managerId + " started at " + environment.launchTime().get() + ": shared input queue "
                + inputQueueUrl + ", worker queue " + workerQueueUrl + ", results queue " + resultsQueueUrl
                + ", manager-clients-n " + arguments.managerClientsN() + ", worker-files-n " + arguments.workerFilesN());

        ManagerStop stop = new ManagerStop();
        Tasks tasks = new Tasks(arguments.managerClientsN());
        TaskActors actors = new TaskActors(TaskActors.threadsFor(arguments.managerClientsN()), log,
                failure -> stop.stopIfWillNotChange(failure, "a queue of the manager"));
        Extender extender = Extender.withoutLimit(queues, stop, log, environment.extendInterval(),
                environment.visibilityTimeoutSeconds());
        TaskJobs jobs = new TaskJobs(queues, storage, arguments.settings().s3Bucket(), inputQueueUrl, workerQueueUrl,
                resultsQueueUrl, tasks, actors, extender, stop, log, environment.retryDelay());

        Thread input = new Thread(new InputLoop(queues, inputQueueUrl, tasks, actors, jobs, extender,
                environment.launchTime(), stop, environment.sleeper(), log), "input");
        Thread results = new Thread(new ResultsLoop(queues, resultsQueueUrl, actors, jobs, stop, environment.sleeper(), log),
                "results");
        input.setDaemon(true);
        results.setDaemon(true);
        input.start();
        results.start();

        try {
            stop.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop.stop("the manager's main thread was interrupted");
        }
        if (!stop.isStopped()) {
            return shutDown(stop, tasks, queues, workerQueueUrl, resultsQueueUrl, log, List.of(input, results), actors, extender);
        }
        return end(stop, log, List.of(input, results), actors, extender);
    }

    /**
     * The end after a failure that will not change (design D11): one message by the reason, the threads interrupted and
     * awaited, the pool and the extender closed. The task messages in hand are neither released nor deleted: they return
     * by their visibility timeout, to another manager (0008, 0022).
     */
    private static int end(ManagerStop stop, Log log, List<Thread> threads, TaskActors actors, Extender extender) {
        log.error("the manager stops: " + stop.reason());
        threads.forEach(Thread::interrupt);
        actors.close();
        awaitThreads(threads, log, true, THREAD_END_WAIT);
        extender.close();
        return 1;
    }

    /**
     * The shutdown on {@code terminate} (P1, design D11): the input thread has ended, so no new task is received; wait
     * until every task has ended, then end the other threads, delete the manager's two queues and return 0. A failure that
     * will not change while waiting ends it with status 1 as usual. The steps that need EC2 (the tag, the workers, the
     * instance) are not here: they belong to {@code scaling-and-lifecycle}.
     */
    private static int shutDown(ManagerStop stop, Tasks tasks, Queues queues, String workerQueueUrl, String resultsQueueUrl,
                                Log log, List<Thread> threads, TaskActors actors, Extender extender) {
        log.info("the manager shuts down: it receives no new task and waits for the tasks it has");
        try {
            while (!tasks.awaitAllPlacesFree(100, TimeUnit.MILLISECONDS)) {
                if (stop.isStopped()) {
                    return end(stop, log, threads, actors, extender);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop.stop("the manager's main thread was interrupted");
            return end(stop, log, threads, actors, extender);
        }
        threads.forEach(Thread::interrupt);
        actors.close();
        awaitThreads(threads, log, false, THREAD_END_WAIT);
        extender.close();
        deleteQueue(queues, workerQueueUrl, "worker queue", log);
        deleteQueue(queues, resultsQueueUrl, "results queue", log);
        log.info("the manager has shut down");
        return 0;
    }

    private static void deleteQueue(Queues queues, String url, String what, Log log) {
        try {
            queues.deleteQueue(url);
        } catch (Throwable e) {
            if (AwsErrors.isQueueMissing(e)) {
                return; // already deleted, for example by the cleanup script: nothing to do (0008)
            }
            log.error("deleting the " + what + " failed; the cleanup script removes it", e);
        }
    }

    /**
     * Waits for the interrupted threads. One that is still in a long poll, which an interrupt does not wake, is left to the
     * end of the process: after a failure that is an error; after a shutdown with status 0 it is only information, since
     * the poll returns within 20 seconds and the process exits.
     */
    static void awaitThreads(List<Thread> threads, Log log, boolean afterFailure, Duration wait) {
        long deadline = System.nanoTime() + wait.toNanos();
        for (Thread thread : threads) {
            try {
                thread.join(Math.max(1, (deadline - System.nanoTime()) / 1_000_000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (thread.isAlive()) {
                String message = "thread " + thread.getName() + " did not end; it is left to the end of the process";
                if (afterFailure) {
                    log.error(message);
                } else {
                    log.info(message);
                }
            }
        }
    }

    private static String describe(CredentialsSource source) {
        return switch (source) {
            case CREDENTIALS_FILE -> "credentials=profile, the credentials file";
            case INSTANCE_PROFILE -> "credentials=instance, the instance profile";
        };
    }
}
