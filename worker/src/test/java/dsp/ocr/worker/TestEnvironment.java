package dsp.ocr.worker;

import dsp.ocr.common.CredentialsSource;
import dsp.ocr.common.FakeEc2;
import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.Queues;
import dsp.ocr.common.Storage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * What the tests of {@code Worker.run} share: the fakes, the recorded pauses and log, fake engines, and the
 * arguments of a worker that runs against them. Nothing here needs AWS, credentials, the internet or eng.traineddata.
 */
final class TestEnvironment {
    static final String BUCKET = "bucket";

    final FakeSqs sqs = new FakeSqs();
    final FakeS3 s3 = new FakeS3();
    final FakeEc2 ec2 = new FakeEc2();
    final CallLog callLog = new CallLog();
    final RecordingLog log = new RecordingLog();
    final List<Duration> pauses = new CopyOnWriteArrayList<>();
    final List<FakeEngine> engines = new CopyOnWriteArrayList<>();
    final AtomicInteger credentialChecks = new AtomicInteger();
    final AtomicInteger clientsCreated = new AtomicInteger();
    final AtomicInteger ec2ClientsCreated = new AtomicInteger();
    final AtomicInteger enginesCreated = new AtomicInteger();
    final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);

    volatile Consumer<CredentialsSource> credentialsCheck = source -> credentialChecks.incrementAndGet();
    volatile Function<Path, Engine> engineFactory = tessdata -> {
        enginesCreated.incrementAndGet();
        FakeEngine engine = new FakeEngine("TEXT");
        engines.add(engine);
        return engine;
    };
    volatile Duration extendInterval = Duration.ofSeconds(60);
    volatile Duration processingLimit = Duration.ofMinutes(5);
    volatile Duration watchInterval = Duration.ofMillis(10);
    /** The instance ID of the manager that the worker watches; set only by a test that runs the worker as on EC2 (0008). */
    volatile String managerInstance;

    final Path tessdata;
    final String workerQueue;
    final String resultsQueue;
    final Queues queues = new Queues(sqs);

    /** The tessdata folder gets an empty eng.traineddata: the fake engines never read it. */
    TestEnvironment(Path tessdataFolder) throws IOException {
        Files.writeString(tessdataFolder.resolve("eng.traineddata"), "");
        tessdata = tessdataFolder;
        workerQueue = queues.createWorkerQueue("t-worker");
        resultsQueue = queues.createQueue("t-results");
        new Storage(s3).createBucketIfMissing(BUCKET, "us-east-1");
        // A receive of the fake answers at once: this pause keeps two spinning threads from reaching its limit of receives.
        sqs.beforeReceive(request -> {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    Worker.Environment environment() {
        return new Worker.Environment(
                source -> credentialsCheck.accept(source),
                (settings, source) -> {
                    clientsCreated.incrementAndGet();
                    return callLog.wrap(sqs);
                },
                (settings, source) -> {
                    clientsCreated.incrementAndGet();
                    return callLog.wrap(s3);
                },
                (settings, source) -> {
                    ec2ClientsCreated.incrementAndGet();
                    return ec2;
                },
                path -> engineFactory.apply(path),
                duration -> pauses.add(duration),
                log, extendInterval, 60, processingLimit, watchInterval);
    }

    String[] arguments(String... extra) {
        List<String> args = new ArrayList<>(List.of(WorkerArgumentsTest.settingsOnly()));
        args.removeIf(a -> a.startsWith("s3.bucket="));
        args.add("s3.bucket=" + BUCKET);
        args.add("ocr.tessdata=" + tessdata.toString().replace('\\', '/'));
        args.add("queue.worker=" + workerQueue);
        args.add("queue.results=" + resultsQueue);
        if (managerInstance == null) {
            args.add("environment=local"); // the loop tests run with no manager to watch (0008)
        } else {
            args.add("manager.instance=" + managerInstance);
        }
        args.addAll(List.of(extra));
        return args.toArray(new String[0]);
    }

    String errText() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    /** A worker running in its own thread, as the main thread of a process would run it. */
    final class Running {
        final AtomicInteger status = new AtomicInteger(Integer.MIN_VALUE);
        final Thread thread;

        Running(String... extraArguments) {
            thread = new Thread(() -> status.set(Worker.run(arguments(extraArguments), err, environment())), "worker-main");
            thread.setDaemon(true);
            thread.start();
        }

        /** Waits for the end of Worker.run and returns its exit status. */
        int await() {
            try {
                thread.join(20_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (thread.isAlive()) {
                throw new AssertionError("Worker.run did not return within 20 seconds");
            }
            return status.get();
        }

        /** Ends the worker the way a manager's end does: the worker queue is deleted. */
        int endByDeletingTheWorkerQueue() {
            sqs.deleteQueue(r -> r.queueUrl(workerQueue));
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
}
