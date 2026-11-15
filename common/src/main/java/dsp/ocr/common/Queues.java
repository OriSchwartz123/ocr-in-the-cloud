package dsp.ocr.common;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.DeleteQueueRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlRequest;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

/**
 * The SQS operations that every component uses (design D4, D5). It keeps no state except the SDK client, so a
 * component can share one instance between its threads. It has no failure policy: an SDK exception reaches the caller.
 */
public final class Queues {
    private static final Logger LOG = LoggerFactory.getLogger(Queues.class);

    /** Visibility timeout of the shared input queue (0007). */
    static final int INPUT_VISIBILITY_TIMEOUT_SECONDS = 60;
    /** Long polling of every receive (0007). */
    static final int WAIT_SECONDS = 20;

    private final SqsClient sqs;
    private final MessageCodec codec = new MessageCodec();
    private final Consumer<String> errorLog;

    public Queues(SqsClient sqs) {
        this(sqs, LOG::error);
    }

    /** For tests: the line that is logged for a message that fails to decode goes to the given consumer. */
    public Queues(SqsClient sqs, Consumer<String> errorLog) {
        this.sqs = sqs;
        this.errorLog = errorLog;
    }

    /** Creates the shared input queue, with a visibility timeout of 60 seconds, and returns its URL. */
    public String createInputQueue(QueueNames names) {
        return sqs.createQueue(CreateQueueRequest.builder()
                .queueName(names.input())
                .attributes(Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, Integer.toString(INPUT_VISIBILITY_TIMEOUT_SECONDS)))
                .build()).queueUrl();
    }

    /** Creates the response queue of a task, with the default visibility timeout (30 seconds), and returns its URL. */
    public String createResponseQueue(QueueNames names, UUID taskId) {
        return sqs.createQueue(CreateQueueRequest.builder().queueName(names.response(taskId)).build()).queueUrl();
    }

    /**
     * Creates a worker queue by its full name, with a visibility timeout of 60 seconds, and returns its URL (0001,
     * "Creating the worker queue before the manager exists"). Creating an existing queue with the same attributes
     * returns the same URL.
     */
    public String createWorkerQueue(String queueName) {
        return sqs.createQueue(CreateQueueRequest.builder()
                .queueName(queueName)
                .attributes(Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, Integer.toString(INPUT_VISIBILITY_TIMEOUT_SECONDS)))
                .build()).queueUrl();
    }

    /** Creates a queue by its full name with the default visibility timeout (30 seconds), and returns its URL. */
    public String createQueue(String queueName) {
        return sqs.createQueue(CreateQueueRequest.builder().queueName(queueName).build()).queueUrl();
    }

    /**
     * The URL of an existing queue by its name, or empty if there is no such queue (0020). It never creates the queue.
     * Any other SDK exception reaches the caller.
     */
    public Optional<String> findQueueUrl(String queueName) {
        try {
            return Optional.of(sqs.getQueueUrl(GetQueueUrlRequest.builder().queueName(queueName).build()).queueUrl());
        } catch (QueueDoesNotExistException e) {
            return Optional.empty();
        }
    }

    public void send(String queueUrl, Message message) {
        sqs.sendMessage(SendMessageRequest.builder().queueUrl(queueUrl).messageBody(codec.encode(message)).build());
    }

    public void delete(String queueUrl, String receiptHandle) {
        sqs.deleteMessage(DeleteMessageRequest.builder().queueUrl(queueUrl).receiptHandle(receiptHandle).build());
    }

    /** Sets the visibility timeout of a received message to the given number of seconds, counted from now. */
    public void setVisibility(String queueUrl, String receiptHandle, int seconds) {
        sqs.changeMessageVisibility(ChangeMessageVisibilityRequest.builder()
                .queueUrl(queueUrl).receiptHandle(receiptHandle).visibilityTimeout(seconds).build());
    }

    /** Makes a received message visible again at once (a visibility timeout of 0, decision 0007). */
    public void release(String queueUrl, String receiptHandle) {
        setVisibility(queueUrl, receiptHandle, 0);
    }

    /**
     * The messages in the queue, the waiting ones and the in-flight ones together (0003): the two approximate counters of
     * SQS, added. In-flight messages are counted too, because otherwise the number drops while the workers receive.
     */
    public int messageCount(String queueUrl) {
        Map<QueueAttributeName, String> attributes = sqs.getQueueAttributes(GetQueueAttributesRequest.builder()
                .queueUrl(queueUrl)
                .attributeNames(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
                        QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE)
                .build()).attributes();
        return Integer.parseInt(attributes.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES))
                + Integer.parseInt(attributes.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE));
    }

    public void deleteQueue(String queueUrl) {
        sqs.deleteQueue(DeleteQueueRequest.builder().queueUrl(queueUrl).build());
    }

    /**
     * Deletes a queue; a queue that no longer exists is not an error (the cleanup script, 0008: a manager or a worker may
     * delete its own queue between the listing and the delete). Any other SDK exception reaches the caller.
     */
    public void deleteQueueIfExists(String queueUrl) {
        try {
            deleteQueue(queueUrl);
        } catch (QueueDoesNotExistException e) {
            // already gone
        }
    }

    /**
     * The URLs of every queue whose name starts with the prefix, in the region of the client, through the paginator
     * (a page holds at most 1,000 URLs). The cleanup script finds the system's queues with it (0001, 0008).
     */
    public java.util.List<String> urlsWithPrefix(String prefix) {
        return sqs.listQueuesPaginator(r -> r.queueNamePrefix(prefix)).stream()
                .flatMap(page -> page.queueUrls().stream()).toList();
    }

    /**
     * The one receive method of every consumer (0007, 0012): one long poll of 20 seconds for one message.
     * Returns empty if no message arrived, or if the message failed to decode as one of the given types; such a message
     * is logged and deleted here, whatever its receive count. The result has the receive count and the send time (0008). The check of the receive count against 3 is the worker's.
     */
    public Optional<Received> receive(String queueUrl, Class<?>... types) {
        ReceiveMessageResponse response = sqs.receiveMessage(ReceiveMessageRequest.builder()
                .queueUrl(queueUrl)
                .waitTimeSeconds(WAIT_SECONDS)
                .maxNumberOfMessages(1)
                .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT,
                        MessageSystemAttributeName.SENT_TIMESTAMP)
                .build());
        if (!response.hasMessages() || response.messages().isEmpty()) {
            return Optional.empty();
        }
        software.amazon.awssdk.services.sqs.model.Message sqsMessage = response.messages().get(0);
        Message message;
        try {
            message = codec.decodeOneOf(sqsMessage.body(), types);
        } catch (MessageFormatException e) {
            errorLog.accept(DecodeFailure.logLine(queueName(queueUrl), sqsMessage.messageId(), e, sqsMessage.body()));
            delete(queueUrl, sqsMessage.receiptHandle());
            return Optional.empty();
        }
        return Optional.of(new Received(message, sqsMessage.receiptHandle(), sqsMessage.messageId(),
                receiveCount(sqsMessage), sentTime(sqsMessage)));
    }

    private static int receiveCount(software.amazon.awssdk.services.sqs.model.Message sqsMessage) {
        String count = sqsMessage.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT);
        if (count == null) {
            // Asked for in every request; a missing count must not look like a first receive (the worker's check, 0007).
            throw new IllegalStateException("SQS message " + sqsMessage.messageId() + " has no ApproximateReceiveCount");
        }
        return Integer.parseInt(count);
    }

    private static Instant sentTime(software.amazon.awssdk.services.sqs.model.Message sqsMessage) {
        String sent = sqsMessage.attributes().get(MessageSystemAttributeName.SENT_TIMESTAMP);
        if (sent == null) {
            // Asked for in every request, like the receive count: a missing time is a bug, not a message from long ago.
            throw new IllegalStateException("SQS message " + sqsMessage.messageId() + " has no SentTimestamp");
        }
        return Instant.ofEpochMilli(Long.parseLong(sent));
    }

    /** The queue's name: the last part of its URL. */
    static String queueName(String queueUrl) {
        return queueUrl.substring(queueUrl.lastIndexOf('/') + 1);
    }
}
