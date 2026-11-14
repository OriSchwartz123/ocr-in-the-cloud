package dsp.ocr.localapp;

import dsp.ocr.common.Done;
import dsp.ocr.common.FakeS3;
import dsp.ocr.common.FakeSqs;
import dsp.ocr.common.Message;
import dsp.ocr.common.MessageCodec;
import dsp.ocr.common.NewTask;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.SummaryLine;
import dsp.ocr.common.SummaryLineCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

/**
 * Plays the manager in the local tests (design D6). The fakes have no long polling, so the done message is put in the
 * response queue when the new task is sent, or, with {@code emptyRoundsBeforeDone}, at the receive after that number of
 * empty ones. Everything a test varies is a field that is set before the run.
 */
final class FakeManager {
    static final String BUCKET = "bucket";

    final FakeSqs sqs;
    final FakeS3 s3;
    private final MessageCodec codec = new MessageCodec();

    /** The summary file of a task; null means that the manager writes none. The default: two texts and one error. */
    Function<NewTask, byte[]> summaryFile = FakeManager::defaultSummary;
    /** Run after the texts and the summary are written and before the done message is sent. */
    Consumer<NewTask> beforeDone = task -> { };
    /** Run after the done message was sent, the last thing the manager does for a new task. */
    Consumer<NewTask> afterDone = task -> { };
    /** The message bodies put in the response queue before the done message (another task's done, or garbage). */
    final List<String> bodiesBeforeDone = new ArrayList<>();
    /** Empty rounds of the client before the done message appears; 0 means that it is there at once. */
    int emptyRoundsBeforeDone;
    /** Whether the manager sends a done message at all. */
    boolean sendsDone = true;
    /** If not null, the manager answers with a done message that carries this error and no summary file (0005). */
    String errorDescription;

    // What the manager saw when the new task arrived.
    NewTask newTask;
    byte[] inputFileBytes;
    List<String> keysAtNewTask = List.of();
    boolean responseQueueExistedAtNewTask;
    private int emptyRounds;
    private boolean doneSent;

    FakeManager(FakeSqs sqs, FakeS3 s3) {
        this.sqs = sqs;
        this.s3 = s3;
    }

    FakeManager install() {
        sqs.afterSend(this::onSend);
        sqs.beforeReceive(request -> {
            if (newTask != null && !doneSent && emptyRoundsBeforeDone > 0 && request.queueUrl().equals(newTask.responseQueueUrl())) {
                if (emptyRounds++ >= emptyRoundsBeforeDone) {
                    sendDone(newTask);
                }
            }
        });
        return this;
    }

    private void onSend(SendMessageRequest request) {
        Message message;
        try {
            message = codec.decode(request.messageBody());
        } catch (RuntimeException e) {
            return;   // not one of ours: a done message, garbage, or a terminate
        }
        if (!(message instanceof NewTask task) || newTask != null) {
            return;
        }
        newTask = task;
        inputFileBytes = s3.bytes(task.inputFile().bucket(), task.inputFile().key());
        keysAtNewTask = s3.keys(task.inputFile().bucket());
        responseQueueExistedAtNewTask = sqs.queueExists(task.responseQueueUrl());
        if (sendsDone && emptyRoundsBeforeDone == 0) {
            sendDone(task);
        }
        afterDone.accept(task);
    }

    private void sendDone(NewTask task) {
        doneSent = true;
        if (errorDescription != null) {
            sqs.sendMessage(r -> r.queueUrl(task.responseQueueUrl())
                    .messageBody(codec.encode(Done.error(task.taskId(), errorDescription))));
            return;
        }
        byte[] summary = summaryFile.apply(task);
        S3Location summaryLocation = summaryLocation(task.taskId());
        if (summary != null) {
            s3.put(BUCKET, summaryLocation.key(), summary);
        }
        for (int n = 1; n <= 3; n++) {
            s3.put(BUCKET, textKey(task.taskId(), n), ("text of image " + n + " שלום").getBytes(StandardCharsets.UTF_8));
        }
        beforeDone.accept(task);
        for (String body : bodiesBeforeDone) {
            sqs.sendMessage(r -> r.queueUrl(task.responseQueueUrl()).messageBody(body));
        }
        sqs.sendMessage(r -> r.queueUrl(task.responseQueueUrl()).messageBody(codec.encode(new Done(task.taskId(), summaryLocation))));
    }

    static S3Location summaryLocation(UUID taskId) {
        return new S3Location(BUCKET, "tasks/" + taskId + "/any-name");
    }

    static String textKey(UUID taskId, int n) {
        return "tasks/" + taskId + "/text-" + n;
    }

    /** Lines 1 and 3 are successes with their texts, line 2 is an error line. */
    static byte[] defaultSummary(NewTask task) {
        SummaryLineCodec lines = new SummaryLineCodec();
        UUID id = task.taskId();
        String text = lines.encode(SummaryLine.success(1, "http://x/1.png", new S3Location(BUCKET, textKey(id, 1)))) + "\n"
                + lines.encode(SummaryLine.error(2, "http://x/2.png", "not an image")) + "\n"
                + lines.encode(SummaryLine.success(3, "http://x/3.png", new S3Location(BUCKET, textKey(id, 3)))) + "\n";
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
