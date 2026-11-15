package dsp.ocr.localapp;

import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.Done;
import dsp.ocr.common.Instances;
import dsp.ocr.common.Launcher;
import dsp.ocr.common.MessageCodec;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.Received;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Terminate;
import dsp.ocr.common.UserData;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import software.amazon.awssdk.awscore.exception.AwsServiceException;

/**
 * The run of one task by the client (design D1-D5, decision 0020): startup, the waiting loop, the HTML, the cleanup,
 * and the {@code terminate} message at the end. One instance per run, used by one thread. It returns the exit status
 * and prints a failure to {@code err}; a run with no failure prints nothing there.
 */
final class TaskRun {
    /** The pause after a failed round of the waiting loop (0020). */
    static final Duration RETRY_PAUSE = Duration.ofSeconds(20);
    /** The safety net reads the managers at most this often while the client waits (0008, "The client's safety net"). */
    static final Duration SAFETY_NET_INTERVAL = Duration.ofMinutes(1);
    /** The longest body in the log line of another task's done message (0012). */
    private static final int MAX_BODY_CHARS = 500;

    private final LocalAppArguments args;
    private final ClientAws aws;
    private final ClientEc2 ec2;
    private final UUID taskId;
    private final Sleeper sleeper;
    private final PrintStream err;
    private final RunLog log;
    private final Leftovers leftovers = new Leftovers();
    private final String taskFolder;

    private String inputQueueUrl;      // known after the shared input queue was created
    private String responseQueueUrl;
    private boolean outputWritten;
    /** Set when sending {@code terminate} stopped on an access failure: the managers are not marked either (0020). */
    private boolean terminateStoppedByAccess;
    /** The last time the safety net read the managers, by the client's clock (0008). */
    private Instant lastSafetyCheck;

    TaskRun(LocalAppArguments args, ClientAws aws, ClientEc2 ec2, UUID taskId, Sleeper sleeper, PrintStream err, RunLog log) {
        this.args = args;
        this.aws = aws;
        this.ec2 = ec2;
        this.taskId = taskId;
        this.sleeper = sleeper;
        this.err = err;
        this.log = log;
        this.taskFolder = "tasks/" + taskId + "/";
    }

    /** The step that found the credentials expired or refused. No further call is made after it (0020). */
    private static final class AccessStop extends RuntimeException {
        private final String what;

        AccessStop(String what, Throwable cause) {
            super(what, cause);
            this.what = what;
        }

        Throwable failure() {
            return getCause();
        }
    }

    /** Returns the exit status: 0 if every step succeeded, 1 otherwise. */
    int run() {
        // The input file's local name is kept only here, in the log: its key in S3 is fixed (0006).
        log.info().accept("task " + taskId + ": input file " + args.inputFile().getFileName());
        int status = 0;
        boolean expired = false;
        try {
            execute();
        } catch (AccessStop e) {
            expired = true;
            status = 1;
            printAccessStop(e.what, e.failure());
        } catch (StepFailure e) {
            status = 1;
            printFailure(e);
        }
        // terminate at the end, whatever failed, unless the credentials expired (0020): the message, and then the mark on every
        // manager, also when the message could not be sent, unless that was an access failure (0008).
        if (args.terminate() && !expired) {
            boolean sent = sendTerminate();
            boolean marked = terminateStoppedByAccess || markManagers();
            if (!sent || !marked) {
                status = 1;
            }
        }
        return status;
    }

    private void execute() {
        S3Location inputFile = new S3Location(aws.bucket(), taskFolder + "input.txt");
        step("creating the bucket", () -> aws.storage().createBucketIfMissing(aws.bucket(), aws.region()));
        inputQueueUrl = step("creating the shared input queue", () -> aws.queues().createInputQueue(aws.names()));
        step("uploading the input file", () -> aws.storage().upload(inputFile, args.inputFile()));
        leftovers.add("the task folder " + taskFolder + " in bucket " + aws.bucket());
        responseQueueUrl = step("creating the response queue",
                () -> aws.queues().createResponseQueue(aws.names(), taskId));
        leftovers.add("the response queue " + aws.names().response(taskId));
        ensureManager();
        step("sending the new task", () -> aws.queues().send(inputQueueUrl,
                new NewTask(taskId, inputFile, responseQueueUrl, args.workerFilesN(), args.managerClientsN())));
        log.info().accept("task " + taskId + ": new task sent");

        Received done = waitForDone();
        leftovers.add("the done message in the response queue");
        log.info().accept("task " + taskId + ": done message received");

        Done doneMessage = (Done) done.message();
        if (doneMessage.errorDescription() != null) {
            // The manager could not process the task (0005, 0022). Unlike a failed HTML build there is nothing to debug on
            // this side, so everything is cleaned up as after a success, and the run fails with the manager's error (0020).
            log.error().accept("task " + taskId + ": the manager could not process the task: " + doneMessage.errorDescription());
            cleanUp(done);
            throw new StepFailure("the manager could not process the task", doneMessage.errorDescription(), null);
        }

        buildHtml(doneMessage);
        log.info().accept("task " + taskId + ": output written to " + args.outputFile());
        cleanUp(done);
    }

    /** The order of 0007, 0001 and 0006: the message, then the queue, then the folder. */
    private void cleanUp(Received done) {
        step("deleting the done message", () -> aws.queues().delete(responseQueueUrl, done.receiptHandle()));
        leftovers.remove("the done message in the response queue");
        deleteResponseQueueAndFolder();
    }

    /** The end of a run that sent no new task: nothing will ever read the folder or answer to the queue (0020). */
    private void deleteResponseQueueAndFolder() {
        step("deleting the response queue", () -> aws.queues().deleteQueue(responseQueueUrl));
        leftovers.remove("the response queue " + aws.names().response(taskId));
        step("deleting the task folder", () -> aws.storage().deleteFolder(aws.bucket(), taskFolder));
        leftovers.remove("the task folder " + taskFolder + " in bucket " + aws.bucket());
    }

    // ---- the manager: an available one, or a new one (ec2-deployment, design D4; 0002, 0003, 0020)

    /**
     * Reads the managers' tags once. If a manager is available the client launches nothing; otherwise it uploads the JARs and
     * launches a manager under the cap. When the system is full, or the launch fails, the new task is not sent: the folder and
     * the response queue are deleted, and the run fails with the message of 0003 (0020).
     */
    void ensureManager() { // package-private: task 7.1 of ec2-deployment runs this step alone, with no task
        List<Instances.Found> managers = step("reading the tags of the managers", () -> ec2.instances().managers());
        Instant now = ec2.clock().instant();
        for (Instances.Found manager : managers) {
            if (ManagerAvailability.available(manager, now)) {
                log.info().accept("task " + taskId + ": the manager " + manager.id() + " is available, no manager is launched");
                return;
            }
        }
        List<String> uploaded = step("uploading the JARs", () -> ec2.jars().uploadIfNeeded());
        log.info().accept("task " + taskId + ": no manager is available; uploaded the JARs " + uploaded);
        try {
            launchManager(now);
        } catch (StepFailure e) {
            deleteResponseQueueAndFolder();
            if (e.getCause() instanceof Launcher.CapReachedException full) {
                throw new StepFailure("launching the manager", "the system is full: " + full.count() + " of " + full.cap()
                        + " instances are in use, and no manager has room. Try again later", full);
            }
            throw new StepFailure("launching the manager", "the launch failed (" + e.reason() + "). Try again later",
                    e.getCause());
        }
    }

    /**
     * Launches one manager through the one launcher, which counts and refuses at the cap, marked {@code starting} with this
     * client as its one client (0002). Used at startup and by the safety net. Throws a {@link StepFailure} whose cause is a
     * {@code CapReachedException} when the system is full.
     */
    private String launchManager(Instant now) {
        Map<String, String> tags = Map.of(
                Instances.ROLE, Instances.ROLE_MANAGER,
                Instances.NAME, "dsp-ocr manager",
                Instances.STATUS, "starting",
                Instances.HEARTBEAT, now.toString(),
                Instances.CAPACITY, Integer.toString(args.managerClientsN()),
                Instances.CLIENTS, "1");
        String script = UserData.forManager(ec2.settings(), args.managerClientsN(), args.workerFilesN());
        String id = step("launching the manager",
                () -> ec2.launcher().launch(ec2.settings().managerInstanceType(), Launcher.CreditMode.STANDARD, tags, script));
        log.info().accept("task " + taskId + ": launched the manager " + id);
        return id;
    }

    // ---- the safety net (0008, "The client's safety net")

    /**
     * Between two receives, at most once a minute by the client's clock: reads the managers, and if none is live, uploads the
     * JARs if needed and launches one as at startup. A launch that cannot be made (the cap is full, or the launch failed) is
     * logged and the client goes on waiting, and the next check tries again: the task is already in the shared input queue.
     * A failed read of the managers is a failed round of the waiting loop (0020); an access failure stops the client.
     */
    private void safetyNet() {
        Instant now = ec2.clock().instant();
        if (lastSafetyCheck != null && now.isBefore(lastSafetyCheck.plus(SAFETY_NET_INTERVAL))) {
            return;
        }
        lastSafetyCheck = now;
        List<Instances.Found> managers = step("reading the tags of the managers", () -> ec2.instances().managers());
        for (Instances.Found manager : managers) {
            if (ManagerAvailability.live(manager, now)) {
                return;
            }
        }
        log.warn().accept("task " + taskId + ": no live manager; the safety net launches one");
        try {
            step("uploading the JARs", () -> ec2.jars().uploadIfNeeded());
            launchManager(now);
        } catch (StepFailure e) {
            if (e.getCause() instanceof Launcher.CapReachedException full) {
                log.warn().accept("task " + taskId + ": the safety net cannot launch a manager, the system is full ("
                        + full.count() + " of " + full.cap() + " instances); the client goes on waiting and tries again in a minute");
            } else {
                log.warn().accept("task " + taskId + ": the safety net could not launch a manager (" + e.what() + ": "
                        + e.reason() + "); the client goes on waiting and tries again in a minute");
            }
        }
    }

    // ---- the waiting loop (D3)

    private Received waitForDone() {
        lastSafetyCheck = ec2.clock().instant();   // the new task was sent a moment ago
        while (true) {
            try {
                Optional<Received> received = aws.queues().receive(responseQueueUrl, Done.class);
                if (received.isEmpty()) {
                    safetyNet();
                    continue;   // the long polling of 20 seconds already made the round last
                }
                Received message = received.get();
                Done done = (Done) message.message();
                if (done.taskId().equals(taskId)) {
                    return message;
                }
                log.error().accept("done message of another task: queue=" + aws.names().response(taskId)
                        + " sqsMessageId=" + message.sqsMessageId() + " expectedTask=" + taskId
                        + " messageTask=" + done.taskId() + " body=" + cut(new MessageCodec().encode(done)));
                aws.queues().delete(responseQueueUrl, message.receiptHandle());
            } catch (AccessStop e) {
                throw e;   // from a step of the safety net: expired credentials or a permanent access failure (0020)
            } catch (RuntimeException e) {
                if (AwsErrors.isCredentialsOrAccessFailure(e)) {
                    throw new AccessStop("waiting for the done message", e);
                }
                if (AwsErrors.isQueueMissing(e)) {
                    throw new StepFailure("waiting for the done message",
                            "the response queue was deleted while the client waited", e);
                }
                log.warn().accept("a round of the waiting loop failed, next round in " + RETRY_PAUSE.toSeconds()
                        + " seconds: " + describe(e));
                pause();
            }
        }
    }

    private void pause() {
        try {
            sleeper.sleep(RETRY_PAUSE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StepFailure("waiting for the done message", "interrupted", e);
        }
    }

    private static String cut(String body) {
        return body.length() <= MAX_BODY_CHARS ? body : body.substring(0, MAX_BODY_CHARS);
    }

    // ---- the summary file and the HTML (D4)

    private void buildHtml(Done done) {
        S3Location summary = done.summaryFile();
        String where = "summary file s3://" + summary.bucket() + "/" + summary.key();
        try {
            byte[] bytes = aws.storage().readBytes(summary)
                    .orElseThrow(() -> new SummaryException(where + " does not exist"));
            String text = decodeStrict(bytes, where);
            HtmlOutput.build(new BufferedReader(new StringReader(text)), new S3TextReader(aws.storage()),
                    Path.of(args.outputFile()));
        } catch (SummaryException e) {
            throw new StepFailure("the summary file is broken", e.getMessage(), e);
        } catch (IOException e) {
            throw new StepFailure("the HTML could not be written", describe(e), e);
        } catch (RuntimeException e) {
            if (AwsErrors.isCredentialsOrAccessFailure(e)) {
                throw new AccessStop("building the HTML", e);
            }
            throw new StepFailure("the HTML could not be built", describe(e), e);
        }
        outputWritten = true;
    }

    /** Invalid bytes are reported and never replaced (0018, 0020). */
    private static String decodeStrict(byte[] bytes, String where) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new SummaryException(where + " is not valid UTF-8", e);
        }
    }

    // ---- marking the managers (0008, "The client's marking")

    /**
     * After {@code terminate} was sent (or failed to be): one read of every manager in every state but {@code terminated}, and
     * one {@code CreateTags} that writes {@code dsp-ocr:marked-for-shutdown} with this client's ID on all of them, so that
     * every manager shuts down and not only the one that receives the message. No manager, no call. Returns false, with the
     * reason printed, if the managers could not be marked.
     */
    boolean markManagers() { // package-private: E1 of scaling-and-lifecycle marks the managers alone, with no task
        try {
            List<String> ids = ec2.instances().managers().stream().map(Instances.Found::id).toList();
            if (ids.isEmpty()) {
                log.info().accept("task " + taskId + ": no manager to mark for shutdown");
                return true;
            }
            ec2.instances().tag(ids, Map.of(Instances.MARKED_FOR_SHUTDOWN, taskId.toString()));
            log.info().accept("task " + taskId + ": marked " + ids.size() + " manager(s) for shutdown");
            return true;
        } catch (RuntimeException e) {
            if (AwsErrors.isExpiredCredentials(e)) {
                err.println("Error: the AWS credentials have expired (marking the managers for shutdown).");
            } else if (AwsErrors.isCredentialsOrAccessFailure(e)) {
                err.println("Error: AWS refused the credentials or the permissions (marking the managers for shutdown): "
                        + describe(e) + ".");
            }
            err.println("The managers were not marked for shutdown: " + describe(e));
            return false;
        }
    }

    // ---- terminate (D2)

    /** Returns false if {@code terminate} could not be sent; the reason is already printed or logged. */
    private boolean sendTerminate() {
        try {
            String url = inputQueueUrl;
            if (url == null) {
                // The run failed before it had the URL. Look it up by name and never create the queue (0020).
                Optional<String> found = aws.queues().findQueueUrl(aws.names().input());
                if (found.isEmpty()) {
                    log.warn().accept("terminate was not sent: the shared input queue " + aws.names().input()
                            + " does not exist");
                    return false;
                }
                url = found.get();
            }
            aws.queues().send(url, new Terminate(taskId));   // the client ID is the task ID (0005)
            log.info().accept("task " + taskId + ": terminate sent");
            return true;
        } catch (RuntimeException e) {
            if (AwsErrors.isCredentialsOrAccessFailure(e)) {
                terminateStoppedByAccess = true;
                printAccessStop("sending terminate", e);
            } else {
                err.println("terminate was not sent: " + describe(e));
            }
            return false;
        }
    }

    // ---- steps and messages (D5)

    private <T> T step(String what, Supplier<T> action) {
        try {
            return action.get();
        } catch (StepFailure | AccessStop e) {
            throw e;
        } catch (RuntimeException e) {
            if (AwsErrors.isCredentialsOrAccessFailure(e)) {
                throw new AccessStop(what, e);
            }
            throw new StepFailure(what, describe(e), e);
        }
    }

    private void step(String what, Runnable action) {
        step(what, () -> {
            action.run();
            return null;
        });
    }

    /** The exception class, the AWS error code if there is one, and the message. Never a key: the SDK's messages have none. */
    static String describe(Throwable e) {
        StringBuilder text = new StringBuilder(e.getClass().getSimpleName());
        if (e instanceof AwsServiceException service && service.awsErrorDetails() != null
                && service.awsErrorDetails().errorCode() != null) {
            text.append(" (").append(service.awsErrorDetails().errorCode()).append(')');
        }
        if (e.getMessage() != null) {
            text.append(": ").append(e.getMessage());
        }
        return text.toString();
    }

    private void printFailure(StepFailure e) {
        err.println("Error: " + e.what() + ": " + e.reason() + ".");
        if (outputWritten) {
            err.println("The output file " + args.outputFile() + " was written and is kept.");
        }
        printLeftovers();
    }

    /** Expired credentials, or a permanent access failure that a retry cannot change (0020). */
    private void printAccessStop(String what, Throwable failure) {
        if (AwsErrors.isExpiredCredentials(failure)) {
            err.println("Error: the AWS credentials have expired (" + what + ").");
            err.println("Start a new session (AWS Details), update the credentials file and run the client again.");
        } else {
            err.println("Error: AWS refused the credentials or the permissions (" + what + "): " + describe(failure) + ".");
            err.println("A retry would not change this. Check the credentials file (AWS Details) and the permissions of "
                    + "the account, and run the client again.");
        }
        if (args.terminate()) {
            err.println("terminate was not sent.");
        }
        printLeftovers();
    }

    private void printLeftovers() {
        List<String> items = leftovers.items();
        if (items.isEmpty()) {
            err.println("Nothing was left in AWS.");
            return;
        }
        err.println("Left in AWS:");
        for (String item : items) {
            err.println("  - " + item);
        }
    }
}
