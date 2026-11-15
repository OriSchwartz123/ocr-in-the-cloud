package dsp.ocr.manager;

import dsp.ocr.common.AwsClients;
import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Extender;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.Log;
import dsp.ocr.common.MissingCredentialsException;
import dsp.ocr.common.PeriodicTask;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Settings;
import dsp.ocr.common.SettingsException;
import dsp.ocr.common.Storage;
import java.io.PrintStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.ec2.Ec2Client;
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
    /** The heartbeat thread writes the time to the manager's tag this often (0002). */
    static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(30);
    /** The scaling thread computes the target number of workers this often, and when a new task was split (0003). */
    static final Duration SCALING_INTERVAL = Duration.ofSeconds(30);
    /** A manager with no active task for this long shuts down (0008, "No clients"). */
    static final Duration NO_CLIENTS_TIME = Duration.ofMinutes(5);

    private Manager() {
    }

    /**
     * Everything that a test replaces: the check of the credentials, the SDK clients (the EC2 client only for a manager that
     * runs on EC2), the instance metadata, the names of the queues, the manager ID, the launch time of a local run, the clock
     * of the heartbeat, the pause after a failed receive, the log and the times of the extender, of the tries again, of the
     * heartbeat, of the scaling and of the shutdown with no clients. {@link #production()} is what {@code main} uses.
     */
    record Environment(Consumer<CredentialsSource> credentialsCheck,
                       BiFunction<Settings, CredentialsSource, SqsClient> sqsFactory,
                       BiFunction<Settings, CredentialsSource, S3Client> s3Factory,
                       BiFunction<Settings, CredentialsSource, Ec2Client> ec2Factory,
                       InstanceMetadata metadata,
                       QueueNames queueNames, Supplier<UUID> managerIds, LaunchTime launchTime, Clock clock,
                       Sleeper sleeper, Log log,
                       Duration extendInterval, int visibilityTimeoutSeconds, Duration retryDelay,
                       Duration heartbeatInterval, Duration scalingInterval, Duration noClientsTime) {
        static Environment production() {
            return new Environment(AwsClients::requireCredentials, AwsClients::sqs, AwsClients::s3, AwsClients::ec2,
                    InstanceMetadata.service(), QueueNames.SYSTEM, UUID::randomUUID, LaunchTime.startOfTheProcess(),
                    Clock.systemUTC(), Sleeper.THREAD, Log.of(LOG), EXTEND_INTERVAL, VISIBILITY_TIMEOUT_SECONDS, RETRY_DELAY,
                    HEARTBEAT_INTERVAL, SCALING_INTERVAL, NO_CLIENTS_TIME);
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
        boolean onEc2 = arguments.location() == ManagerArguments.Location.EC2;
        // A local manager makes no call to EC2 and creates no EC2 client (0022, "The manager on a local computer").
        try (SqsClient sqs = environment.sqsFactory().apply(arguments.settings(), arguments.credentials());
             S3Client s3 = environment.s3Factory().apply(arguments.settings(), arguments.credentials());
             Ec2Client ec2 = onEc2 ? environment.ec2Factory().apply(arguments.settings(), arguments.credentials()) : null) {
            return runWithClients(arguments, err, environment, sqs, s3, ec2);
        }
    }

    private static int runWithClients(ManagerArguments arguments, PrintStream err, Environment environment,
                                      SqsClient sqs, S3Client s3, Ec2Client ec2) {
        Log log = environment.log();
        // A message that fails to decode is logged through the manager's log (0012).
        Queues queues = new Queues(sqs, log::error);
        Storage storage = new Storage(s3);
        UUID managerId = environment.managerIds().get();
        QueueNames names = environment.queueNames();

        // On EC2 the instance ID comes from the metadata service and the launch time from EC2, both once (0022, design D7).
        // Nothing is created yet, so a failure here leaves nothing behind.
        LaunchTime launchTime = environment.launchTime();
        Instances instances = null;
        String instanceId = null;
        if (ec2 != null) {
            instances = new Instances(ec2);
            try {
                instanceId = environment.metadata().instanceId();
                Instant launch = instances.launchTime(instanceId);
                launchTime = () -> launch;
            } catch (Throwable e) {
                log.error("startup failed: the instance ID and the launch time could not be read", e);
                err.println("Startup error: reading the instance ID and the launch time failed: " + e.getMessage());
                return 1;
            }
        }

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

        ManagerStop stop = new ManagerStop();
        // The number of clients in the tag follows the number of active tasks: a change asks the heartbeat thread for a write.
        AtomicReference<PeriodicTask> heartbeatRef = new AtomicReference<>();
        AtomicReference<PeriodicTask> scalingRef = new AtomicReference<>();
        // Since when the manager has had no task: its startup, or the end of its last task (0008).
        IdleTracker idle = new IdleTracker(environment.clock());
        Tasks tasks = new Tasks(arguments.managerClientsN(), count -> {
            idle.tasksChanged(count);
            PeriodicTask heartbeat = heartbeatRef.get();
            if (heartbeat != null) {
                heartbeat.runNow();
            }
        });
        ManagerTags tags = ec2 == null ? null : new ManagerTags(instances, instanceId, managerId,
                arguments.managerClientsN(), environment.clock()::instant, tasks::size);
        if (tags != null) {
            // The manager is up and its queues exist: it overwrites what the launching client set while it was booting (0002).
            try {
                tags.writeStartup();
            } catch (Throwable e) {
                log.error("startup failed: writing the tags of the instance failed", e);
                err.println("Startup error: writing the tags of the instance failed: " + e.getMessage());
                deleteQueue(queues, workerQueueUrl, "worker queue", log);
                deleteQueue(queues, resultsQueueUrl, "results queue", log);
                return 1;
            }
        }
        log.info("manager " + managerId + " started at " + launchTime.get()
                + (instanceId == null ? "" : " on the instance " + instanceId) + ": shared input queue " + inputQueueUrl
                + ", worker queue " + workerQueueUrl + ", results queue " + resultsQueueUrl + ", manager-clients-n "
                + arguments.managerClientsN() + ", worker-files-n " + arguments.workerFilesN());

        TaskActors actors = new TaskActors(TaskActors.threadsFor(arguments.managerClientsN()), log,
                failure -> stop.stopIfWillNotChange(failure, "a queue of the manager"));
        Extender extender = Extender.withoutLimit(queues, stop, log, environment.extendInterval(),
                environment.visibilityTimeoutSeconds());
        TaskJobs jobs = new TaskJobs(queues, storage, arguments.settings().s3Bucket(), inputQueueUrl, workerQueueUrl,
                resultsQueueUrl, tasks, actors, extender, stop, log, environment.retryDelay(), () -> {
                    PeriodicTask scaling = scalingRef.get();
                    if (scaling != null) {
                        scaling.runNow();
                    }
                });

        Thread input = new Thread(new InputLoop(queues, inputQueueUrl, tasks, actors, jobs, extender,
                launchTime, stop, environment.sleeper(), log), "input");
        Thread results = new Thread(new ResultsLoop(queues, resultsQueueUrl, actors, jobs, stop, environment.sleeper(), log),
                "results");
        input.setDaemon(true);
        results.setDaemon(true);
        input.start();
        results.start();

        // The heartbeat and the scaling run only on EC2: one thread each, so no two rounds of one of them overlap (0002, 0003).
        List<PeriodicTask> periodic = new ArrayList<>();
        if (tags != null) {
            Scaler scaler = new Scaler(queues, workerQueueUrl, resultsQueueUrl, instances,
                    new Launcher(ec2, instances, arguments.settings(), Map.of()), arguments.settings(), managerId,
                    instanceId, arguments.workerFilesN(), log);
            HeartbeatRound round = new HeartbeatRound(tags, instances, instanceId, stop, idle, environment.noClientsTime(), log);
            PeriodicTask heartbeat = new PeriodicTask("heartbeat", environment.heartbeatInterval(), round, "EC2", log, stop);
            PeriodicTask scaling = new PeriodicTask("scaling", environment.scalingInterval(), scaler, "EC2", log, stop);
            periodic.add(heartbeat);
            periodic.add(scaling);
            heartbeatRef.set(heartbeat);
            scalingRef.set(scaling);
            heartbeat.start();
            scaling.start();
        }

        try {
            stop.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop.stop("the manager's main thread was interrupted");
        }
        if (!stop.isStopped()) {
            Ec2Side ec2Side = tags == null ? null : new Ec2Side(tags, instances, managerId, scalingRef.get());
            return shutDown(stop, tasks, jobs, queues, workerQueueUrl, resultsQueueUrl, log, List.of(input, results), actors,
                    extender, periodic, ec2Side);
        }
        return end(stop, log, List.of(input, results), actors, extender, periodic);
    }

    /**
     * The end after a failure that will not change (design D11): one message by the reason, the threads interrupted and
     * awaited, the pool and the extender closed. The task messages in hand are neither released nor deleted: they return
     * by their visibility timeout, to another manager (0008, 0022).
     */
    private static int end(ManagerStop stop, Log log, List<Thread> threads, TaskActors actors, Extender extender,
                           List<PeriodicTask> periodic) {
        log.error("the manager stops: " + stop.reason());
        threads.forEach(Thread::interrupt);
        actors.close();
        awaitThreads(threads, log, true, THREAD_END_WAIT);
        extender.close();
        periodic.forEach(PeriodicTask::close);
        return 1;
    }

    /** What only a manager on EC2 has: its own tags, its instances, its ID and its scaling thread (0008). */
    private record Ec2Side(ManagerTags tags, Instances instances, UUID managerId, PeriodicTask scaling) {
    }

    /**
     * The one shutdown procedure of 0008, for all three triggers (the tag, a {@code terminate} message, and no clients). It
     * runs in the main thread, so its steps never interleave:
     *
     * <ol>
     *   <li>The finishes of the tasks are held, and on EC2 the status {@code shutting-down} is written. The input thread
     *       receives no new task: one that a long poll returns now is released (0008, 0022).</li>
     *   <li>Wait until every task it has has all its results. A task that completes earlier waits for the others: its summary
     *       file and its done message wait, as the assignment orders (p. 2).</li>
     *   <li>On EC2, the scaling thread is closed and every worker of this manager is terminated, never stopped.</li>
     *   <li>The finishes are released: each task writes its summary file and sends its done message as usual, with the tries
     *       again of 0022. Wait until every task has ended.</li>
     *   <li>The threads end, the manager's worker queue and results queue are deleted (not the clients' response queues),
     *       and it returns 0; user-data then uploads the log and terminates the instance (0024).</li>
     * </ol>
     *
     * The heartbeat thread runs through steps 2 to 4, so that the workers do not judge the manager dead while it waits. A
     * failure that will not change at any point ends it with status 1 as usual (0022).
     */
    private static int shutDown(ManagerStop stop, Tasks tasks, TaskJobs jobs, Queues queues, String workerQueueUrl,
                                String resultsQueueUrl, Log log, List<Thread> threads, TaskActors actors, Extender extender,
                                List<PeriodicTask> periodic, Ec2Side ec2) {
        log.info("the manager shuts down (" + stop.shutdownTrigger() + "): it receives no new task and waits for the tasks it has");
        tasks.holdFinishes();
        if (ec2 != null) {
            try {
                ec2.tags().writeStatus("shutting-down");
            } catch (Throwable e) {
                if (stop.stopIfWillNotChange(e, "EC2")) {
                    return end(stop, log, threads, actors, extender, periodic);
                }
                // The client's check still leaves a marked manager out, and the shutdown does not depend on the tag.
                log.error("writing the status shutting-down failed; the shutdown goes on", e);
            }
        }
        try {
            while (!tasks.awaitAllResultsComplete(100, TimeUnit.MILLISECONDS)) {
                if (stop.isStopped()) {
                    return end(stop, log, threads, actors, extender, periodic);
                }
            }
            if (ec2 != null) {
                ec2.scaling().close(); // no worker is launched from here on
                terminateWorkers(ec2, stop, log);
                if (stop.isStopped()) {
                    return end(stop, log, threads, actors, extender, periodic);
                }
            }
            log.info("every result of every task has arrived and the workers are terminated: the summary files and the done "
                    + "messages are sent now");
            jobs.releaseFinishes();
            while (!tasks.awaitNoTasks(100, TimeUnit.MILLISECONDS)) {
                if (stop.isStopped()) {
                    return end(stop, log, threads, actors, extender, periodic);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stop.stop("the manager's main thread was interrupted");
            return end(stop, log, threads, actors, extender, periodic);
        }
        threads.forEach(Thread::interrupt);
        actors.close();
        awaitThreads(threads, log, false, THREAD_END_WAIT);
        extender.close();
        periodic.forEach(PeriodicTask::close);
        deleteQueue(queues, workerQueueUrl, "worker queue", log);
        deleteQueue(queues, resultsQueueUrl, "results queue", log);
        log.info("the manager has shut down");
        return 0;
    }

    /**
     * Terminates every worker that carries this manager's ID, in every state but {@code terminated} (a {@code stopped} one
     * too), in one call, and never stops one (0008). A failure is logged and the shutdown goes on: once the queues are
     * deleted, the workers end on their own (0021).
     */
    private static void terminateWorkers(Ec2Side ec2, ManagerStop stop, Log log) {
        try {
            List<String> ids = ec2.instances().workersOf(ec2.managerId().toString()).stream().map(Instances.Found::id).toList();
            if (ids.isEmpty()) {
                log.info("the manager has no worker to terminate");
                return;
            }
            ec2.instances().terminate(ids);
            log.info("the manager terminated its " + ids.size() + " worker(s): " + ids);
        } catch (Throwable e) {
            if (stop.stopIfWillNotChange(e, "EC2")) {
                log.error("stopping: " + stop.reason() + " (terminating the workers failed)");
            } else {
                log.error("terminating the workers failed (" + e.getClass().getName() + "); the shutdown goes on, and the "
                        + "workers end when their queues are deleted", e);
            }
        }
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
