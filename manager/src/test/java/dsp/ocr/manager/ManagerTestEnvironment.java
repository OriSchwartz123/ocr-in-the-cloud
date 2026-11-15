package dsp.ocr.manager;

import dsp.ocr.common.CallLog;
import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.Done;
import dsp.ocr.common.FakeEc2;
import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.ImageTask;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.OcrResult;
import dsp.ocr.common.QueueNames;
import dsp.ocr.common.Queues;
import dsp.ocr.common.RecordingLog;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Storage;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * What the tests of {@code Manager.run} share: the fakes, the recorded pauses and log, a test that plays the worker, and
 * the arguments of a manager that runs against them. Nothing here needs AWS, credentials or the internet.
 */
final class ManagerTestEnvironment {
    static final String BUCKET = "bucket";
    static final UUID MANAGER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    /** The launch time of the manager in the tests; the fake's clock is set around it for the terminate tests. */
    static final Instant LAUNCH = Instant.parse("2026-11-14T10:00:00Z");

    final FakeSqs sqs = new FakeSqs();
    final FakeS3 s3 = new FakeS3();
    /** The EC2 of the tests of a manager that runs on EC2 (ec2-deployment); a local manager never calls it. */
    final FakeEc2 ec2 = new FakeEc2();
    final CallLog callLog = new CallLog();
    final RecordingLog log = new RecordingLog();
    final List<Duration> pauses = new CopyOnWriteArrayList<>();
    final AtomicInteger credentialChecks = new AtomicInteger();
    final AtomicInteger clientsCreated = new AtomicInteger();
    final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    final QueueNames names = new QueueNames("dsp-ocr-test-m1");
    final Queues queues = new Queues(sqs);
    final Storage storage = new Storage(s3);

    volatile Consumer<CredentialsSource> credentialsCheck = source -> credentialChecks.incrementAndGet();
    /** Reads of an input file whose key contains this text wait for {@link #readGate}; null: no gate. */
    volatile String gatedKey;
    final CountDownLatch readStarted = new CountDownLatch(1);
    final CountDownLatch readGate = new CountDownLatch(1);
    /** Every read of an input file throws this, while it is not null. */
    volatile RuntimeException readFailure;
    volatile Instant launch = LAUNCH;
    volatile Duration extendInterval = Duration.ofSeconds(60);
    volatile Duration retryDelay = Duration.ofMillis(50);
    /** The instance ID that the metadata service gives; a test sets it, or makes the service fail with {@link #metadataFailure}. */
    volatile String instanceId = "i-0manager000000001";
    volatile RuntimeException metadataFailure;
    volatile Instant clockNow = LAUNCH.plusSeconds(10);
    /** Long, so that the heartbeat and the scaling run only when a test asks for a round or sets a short interval. */
    volatile Duration heartbeatInterval = Duration.ofHours(1);
    volatile Duration scalingInterval = Duration.ofHours(1);
    /** How long with no active task before the manager shuts down (0008): long, so that only the tests of that trigger set it. */
    volatile Duration noClientsTime = Duration.ofHours(10);

    String inputQueue;
    String workerQueue;
    String resultsQueue;

    ManagerTestEnvironment() {
        new Storage(s3).createBucketIfMissing(BUCKET, "us-east-1");
        sqs.setClock(Clock.fixed(LAUNCH.minusSeconds(3600), ZoneOffset.UTC));
        // A receive of the fake answers at once: this pause keeps the two spinning threads from reaching its limit of receives.
        sqs.beforeReceive(request -> {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /** Creates the three queues of the manager before it starts, with the attributes it uses, so the test knows their URLs. */
    void prepareQueues() {
        inputQueue = queues.createInputQueue(names);
        workerQueue = queues.createWorkerQueue(names.worker(MANAGER_ID));
        resultsQueue = queues.createQueue(names.results(MANAGER_ID));
    }

    Manager.Environment environment() {
        return new Manager.Environment(
                source -> credentialsCheck.accept(source),
                (settings, source) -> {
                    clientsCreated.incrementAndGet();
                    return callLog.wrap(sqs);
                },
                (settings, source) -> {
                    clientsCreated.incrementAndGet();
                    return guarded(callLog.wrap(s3));
                },
                (settings, source) -> {
                    clientsCreated.incrementAndGet();
                    return ec2;
                },
                () -> {
                    RuntimeException failure = metadataFailure;
                    if (failure != null) {
                        throw failure;
                    }
                    return instanceId;
                },
                names, () -> MANAGER_ID, () -> launch,
                new Clock() {
                    @Override
                    public java.time.ZoneId getZone() {
                        return ZoneOffset.UTC;
                    }

                    @Override
                    public Clock withZone(java.time.ZoneId zone) {
                        return this;
                    }

                    @Override
                    public Instant instant() {
                        return clockNow;
                    }
                },
                duration -> {
                    pauses.add(duration);
                    Thread.sleep(5);
                },
                log, extendInterval, 60, retryDelay, heartbeatInterval, scalingInterval, noClientsTime);
    }

    /** A client that makes a read of an input file wait for the gate, or fail, when the test asks; everything else goes through. */
    private software.amazon.awssdk.services.s3.S3Client guarded(software.amazon.awssdk.services.s3.S3Client target) {
        return (software.amazon.awssdk.services.s3.S3Client) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {software.amazon.awssdk.services.s3.S3Client.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getObjectAsBytes") && args != null
                            && args[0] instanceof software.amazon.awssdk.services.s3.model.GetObjectRequest request) {
                        RuntimeException failure = readFailure;
                        if (failure != null) {
                            throw failure;
                        }
                        String gated = gatedKey;
                        if (gated != null && request.key().contains(gated)) {
                            readStarted.countDown();
                            readGate.await(15, TimeUnit.SECONDS);
                        }
                    }
                    try {
                        return method.invoke(target, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** The arguments of a manager that runs on a local computer (environment=local): the tests of manager-core and before. */
    String[] arguments(int managerClientsN, String... extra) {
        List<String> args = new ArrayList<>(List.of(ec2Arguments(managerClientsN)));
        args.add("environment=local");
        args.addAll(List.of(extra));
        return args.toArray(new String[0]);
    }

    /** The arguments of a manager that runs on EC2: no {@code environment} argument, as user-data gives none (0022). */
    String[] ec2Arguments(int managerClientsN, String... extra) {
        List<String> args = new ArrayList<>(List.of("aws.region=us-east-1", "s3.bucket=" + BUCKET, "ami.id=ami-1",
                "manager.instance.type=t3.small", "worker.instance.type=t3.medium", "instances.global.cap=9",
                "manager.clients.n=" + managerClientsN, "worker.files.n=5", "credentials=profile"));
        args.addAll(List.of(extra));
        return args.toArray(new String[0]);
    }

    String errText() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    // ---- Tasks of a client

    static String inputKey(UUID taskId) {
        return "tasks/" + taskId + "/input.txt";
    }

    S3Location inputOf(UUID taskId) {
        return new S3Location(BUCKET, inputKey(taskId));
    }

    UUID uploadInput(String content) {
        return uploadInput(content.getBytes(StandardCharsets.UTF_8));
    }

    UUID uploadInput(byte[] content) {
        UUID id = UUID.randomUUID();
        s3.put(BUCKET, inputKey(id), content);
        return id;
    }

    /** The client's side of a new task: its response queue, and the message in the shared input queue. */
    String sendNewTask(UUID taskId) {
        String responseQueue = queues.createResponseQueue(names, taskId);
        queues.send(inputQueue, new NewTask(taskId, inputOf(taskId), responseQueue, 5, 1));
        return responseQueue;
    }

    /** Waits for the done message of the response queue and returns it, deleting it as the client would. */
    Done awaitDone(String responseQueue) {
        waitUntil(() -> sqs.messageCount(responseQueue) >= 1);
        var received = queues.receive(responseQueue, Done.class).orElseThrow();
        queues.delete(responseQueue, received.receiptHandle());
        return (Done) received.message();
    }

    String summaryText(Done done) {
        return new String(s3.bytes(done.summaryFile().bucket(), done.summaryFile().key()), StandardCharsets.UTF_8);
    }

    // ---- A test that plays the worker

    /** The result that the played worker sends for an image task: a success, or "HTTP 404" for a link that contains "bad". */
    static OcrResult resultFor(ImageTask task) {
        if (task.link().contains("bad")) {
            return OcrResult.error(task.taskId(), task.lineNumber(), task.link(), "HTTP 404");
        }
        return OcrResult.success(task.taskId(), task.lineNumber(), task.link(),
                new S3Location(BUCKET, "tasks/" + task.taskId() + "/texts/" + task.lineNumber() + ".txt"));
    }

    /** From now on every image task sent to the worker queue is answered at once, in the thread of the sender. */
    void playWorker() {
        sqs.afterSend(request -> {
            if (request.queueUrl().equals(workerQueue)) {
                ImageTask task = (ImageTask) new dsp.ocr.common.MessageCodec().decode(request.messageBody());
                queues.send(resultsQueue, resultFor(task));
            }
        });
    }

    /** The image tasks in the worker queue now, received and deleted by the test, in the order they were sent. */
    List<ImageTask> takeImageTasks() {
        List<ImageTask> tasks = new ArrayList<>();
        while (sqs.messageCount(workerQueue) > 0) {
            var received = queues.receive(workerQueue, ImageTask.class).orElseThrow();
            queues.delete(workerQueue, received.receiptHandle());
            tasks.add((ImageTask) received.message());
        }
        return tasks;
    }

    // ---- The manager, running in its own thread as the main thread of a process would run it

    final class Running {
        final AtomicInteger status = new AtomicInteger(Integer.MIN_VALUE);
        final Thread thread;

        Running(int managerClientsN, String... extraArguments) {
            this(false, managerClientsN, extraArguments);
        }

        /** {@code onEc2}: the manager of a launched instance, with no {@code environment} argument; else a local manager. */
        Running(boolean onEc2, int managerClientsN, String... extraArguments) {
            String[] arguments = onEc2 ? ec2Arguments(managerClientsN, extraArguments) : arguments(managerClientsN, extraArguments);
            thread = new Thread(() -> status.set(Manager.run(arguments, err, environment())), "manager-main");
            thread.setDaemon(true);
            thread.start();
        }

        boolean ended() {
            return !thread.isAlive();
        }

        /** Waits for the end of Manager.run and returns its exit status. */
        int await() {
            try {
                thread.join(20_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (thread.isAlive()) {
                throw new AssertionError("Manager.run did not return within 20 seconds");
            }
            return status.get();
        }

        /** Sends a terminate message that the manager takes as sent after its launch, and waits for the end. */
        int terminate() {
            sqs.setClock(Clock.fixed(launch.plusSeconds(10), ZoneOffset.UTC));
            queues.send(inputQueue, new dsp.ocr.common.Terminate(UUID.randomUUID()));
            return await();
        }
    }

    static void waitUntil(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("the condition did not become true within 15 seconds");
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    static void pause(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
