package dsp.ocr.common;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityResponse;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.CreateQueueResponse;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageResponse;
import software.amazon.awssdk.services.sqs.model.DeleteQueueRequest;
import software.amazon.awssdk.services.sqs.model.DeleteQueueResponse;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueAttributesResponse;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlRequest;
import software.amazon.awssdk.services.sqs.model.GetQueueUrlResponse;
import software.amazon.awssdk.services.sqs.model.ListQueuesRequest;
import software.amazon.awssdk.services.sqs.model.ListQueuesResponse;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;
import software.amazon.awssdk.services.sqs.model.QueueNameExistsException;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageResponse;

/**
 * An in-memory SQS for local tests (design D9). It implements only the methods that the code calls; every other
 * method keeps the SDK's default, which throws. It does not reproduce timing: a received message stays hidden until it
 * is deleted, released (visibility 0) or made visible by the test.
 */
public final class FakeSqs implements SqsClient {
    private static final int MAX_RECEIVES = 1000;
    private static final String URL_PREFIX = "https://sqs.fake.amazonaws.com/000000000000/";

    private static final class Stored {
        final String id = UUID.randomUUID().toString();
        final String body;
        final Instant sent;
        int receiveCount;
        boolean hidden;
        String handle;

        Stored(String body, Instant sent) {
            this.body = body;
            this.sent = sent;
        }
    }

    private static final class FakeQueue {
        final Map<QueueAttributeName, String> attributes;
        final List<Stored> messages = new ArrayList<>();

        FakeQueue(Map<QueueAttributeName, String> attributes) {
            this.attributes = attributes;
        }
    }

    private Clock clock = Clock.systemUTC();
    private final Map<String, FakeQueue> queues = new LinkedHashMap<>();
    private final Map<String, RuntimeException> failures = new HashMap<>();
    private final Map<String, Integer> skips = new HashMap<>();
    private final List<Consumer<SendMessageRequest>> afterSendHooks = new ArrayList<>();
    private final List<Consumer<ReceiveMessageRequest>> beforeReceiveHooks = new ArrayList<>();
    private int staleListings;
    private final Map<String, Integer> stale = new HashMap<>();
    public final List<CreateQueueRequest> createRequests = new ArrayList<>();
    public final List<SendMessageRequest> sendRequests = new ArrayList<>();
    public final List<ReceiveMessageRequest> receiveRequests = new ArrayList<>();
    public final List<ChangeMessageVisibilityRequest> visibilityRequests = new ArrayList<>();
    public final List<DeleteMessageRequest> deleteRequests = new ArrayList<>();
    public final List<GetQueueAttributesRequest> attributeRequests = new ArrayList<>();

    /** The given exception is thrown by the next call of the named method (for example "receiveMessage"), once. */
    public synchronized void failNext(String method, RuntimeException error) {
        failures.put(method, error);
    }

    /** The clock that gives the send time of every message sent from now on (what SQS returns as SentTimestamp). */
    /** As SQS: a queue that is deleted is still listed by the next {@code listings} calls of listQueues (cleanup-script, D6). */
    public synchronized void keepListingDeletedQueues(int listings) {
        this.staleListings = listings;
    }

    public synchronized void setClock(Clock clock) {
        this.clock = clock;
    }

    /** Makes every hidden message of the queue visible, as if its visibility timeout had passed. */
    public synchronized void makeAllVisible(String queueUrl) {
        queue(queueUrl).messages.forEach(m -> m.hidden = false);
    }

    public synchronized int messageCount(String queueUrl) {
        return queue(queueUrl).messages.size();
    }

    public synchronized boolean queueExists(String queueUrl) {
        return queues.containsKey(queueUrl);
    }

    public synchronized Map<QueueAttributeName, String> attributesOf(String queueUrl) {
        return Map.copyOf(queue(queueUrl).attributes);
    }

    public synchronized List<String> queueUrls() {
        return List.copyOf(queues.keySet());
    }

    /** The exception is thrown by the call of the named method after {@code calls} calls that succeed, once. */
    public synchronized void failAfter(String method, int calls, RuntimeException error) {
        failures.put(method, error);
        skips.put(method, calls);
    }

    /** Runs after every successful send, in the thread of the sender: a test plays the manager with it. */
    public synchronized void afterSend(Consumer<SendMessageRequest> hook) {
        afterSendHooks.add(hook);
    }

    /** Runs at the start of every receive (after a failure set with failNext), before the queue is read. */
    public synchronized void beforeReceive(Consumer<ReceiveMessageRequest> hook) {
        beforeReceiveHooks.add(hook);
    }

    private void maybeFail(String method) {
        Integer skip = skips.get(method);
        if (skip != null && skip > 0) {
            skips.put(method, skip - 1);
            return;
        }
        RuntimeException error = failures.remove(method);
        if (error != null) {
            throw error;
        }
    }

    private FakeQueue queue(String url) {
        FakeQueue queue = queues.get(url);
        if (queue == null) {
            throw QueueDoesNotExistException.builder().message("The specified queue does not exist.").build();
        }
        return queue;
    }

    @Override
    public synchronized CreateQueueResponse createQueue(CreateQueueRequest request) {
        maybeFail("createQueue");
        createRequests.add(request);
        String url = URL_PREFIX + request.queueName();
        Map<QueueAttributeName, String> attributes = new HashMap<>(request.attributes());
        FakeQueue existing = queues.get(url);
        if (existing == null) {
            queues.put(url, new FakeQueue(attributes));
        } else if (!existing.attributes.equals(attributes)) {
            throw QueueNameExistsException.builder()
                    .message("A queue already exists with the same name and a different value for attributes").build();
        }
        return CreateQueueResponse.builder().queueUrl(url).build();
    }

    @Override
    public synchronized GetQueueUrlResponse getQueueUrl(GetQueueUrlRequest request) {
        maybeFail("getQueueUrl");
        String url = URL_PREFIX + request.queueName();
        if (!queues.containsKey(url)) {
            throw QueueDoesNotExistException.builder().message("The specified queue does not exist.").build();
        }
        return GetQueueUrlResponse.builder().queueUrl(url).build();
    }

    @Override
    public synchronized DeleteQueueResponse deleteQueue(DeleteQueueRequest request) {
        maybeFail("deleteQueue");
        queue(request.queueUrl());
        queues.remove(request.queueUrl());
        if (staleListings > 0) {
            stale.put(request.queueUrl(), staleListings);
        }
        return DeleteQueueResponse.builder().build();
    }

    /**
     * Only the two counters of the messages: the waiting ones (not hidden) and the in-flight ones (hidden), as SQS counts
     * them, exactly. The real counters are approximate (0003).
     */
    @Override
    public synchronized GetQueueAttributesResponse getQueueAttributes(GetQueueAttributesRequest request) {
        maybeFail("getQueueAttributes");
        attributeRequests.add(request);
        FakeQueue queue = queue(request.queueUrl());
        long hidden = queue.messages.stream().filter(m -> m.hidden).count();
        Map<QueueAttributeName, String> attributes = new HashMap<>();
        for (QueueAttributeName name : request.attributeNames()) {
            if (name == QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES) {
                attributes.put(name, Long.toString(queue.messages.size() - hidden));
            } else if (name == QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE) {
                attributes.put(name, Long.toString(hidden));
            } else {
                throw new IllegalArgumentException("FakeSqs does not know the attribute " + name);
            }
        }
        return GetQueueAttributesResponse.builder().attributes(attributes).build();
    }

    @Override
    public synchronized SendMessageResponse sendMessage(SendMessageRequest request) {
        maybeFail("sendMessage");
        sendRequests.add(request);
        Stored stored = new Stored(request.messageBody(), clock.instant());
        queue(request.queueUrl()).messages.add(stored);
        for (Consumer<SendMessageRequest> hook : List.copyOf(afterSendHooks)) {
            hook.accept(request);
        }
        return SendMessageResponse.builder().messageId(stored.id).build();
    }

    @Override
    public synchronized ReceiveMessageResponse receiveMessage(ReceiveMessageRequest request) {
        maybeFail("receiveMessage");
        receiveRequests.add(request);
        if (receiveRequests.size() > MAX_RECEIVES) {
            // The fakes do not wait, so a loop that never ends would fill the memory; fail the test instead.
            throw new IllegalStateException("more than " + MAX_RECEIVES + " receives: a loop that never ends");
        }
        for (Consumer<ReceiveMessageRequest> hook : List.copyOf(beforeReceiveHooks)) {
            hook.accept(request);
        }
        FakeQueue queue = queue(request.queueUrl());
        for (Stored stored : queue.messages) {
            if (!stored.hidden) {
                stored.hidden = true;
                stored.receiveCount++;
                stored.handle = "handle-" + UUID.randomUUID();
                Message.Builder message = Message.builder()
                        .messageId(stored.id).body(stored.body).receiptHandle(stored.handle);
                Map<MessageSystemAttributeName, String> attributes = new HashMap<>();
                if (request.messageSystemAttributeNames().contains(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT)) {
                    attributes.put(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT,
                            Integer.toString(stored.receiveCount));
                }
                if (request.messageSystemAttributeNames().contains(MessageSystemAttributeName.SENT_TIMESTAMP)) {
                    attributes.put(MessageSystemAttributeName.SENT_TIMESTAMP, Long.toString(stored.sent.toEpochMilli()));
                }
                message.attributes(attributes);
                return ReceiveMessageResponse.builder().messages(message.build()).build();
            }
        }
        return ReceiveMessageResponse.builder().build();
    }

    @Override
    public synchronized DeleteMessageResponse deleteMessage(DeleteMessageRequest request) {
        maybeFail("deleteMessage");
        deleteRequests.add(request);
        queue(request.queueUrl()).messages.removeIf(m -> request.receiptHandle().equals(m.handle));
        return DeleteMessageResponse.builder().build();
    }

    @Override
    public synchronized ChangeMessageVisibilityResponse changeMessageVisibility(ChangeMessageVisibilityRequest request) {
        maybeFail("changeMessageVisibility");
        visibilityRequests.add(request);
        for (Stored stored : queue(request.queueUrl()).messages) {
            if (request.receiptHandle().equals(stored.handle)) {
                if (!stored.hidden) {
                    // As SQS: a message that is visible again (its timeout passed, or a test made it visible) is not in flight,
                    // so its old handle cannot hide it again. Without this, an extender hides it again and no receive finds it.
                    throw AwsFailures.withCode("MessageNotInflight");
                }
                stored.hidden = request.visibilityTimeout() > 0;
            }
        }
        return ChangeMessageVisibilityResponse.builder().build();
    }

    @Override
    public synchronized ListQueuesResponse listQueues(ListQueuesRequest request) {
        maybeFail("listQueues");
        String prefix = request.queueNamePrefix() == null ? "" : request.queueNamePrefix();
        List<String> urls = new ArrayList<>(queues.keySet().stream()
                .filter(u -> u.substring(URL_PREFIX.length()).startsWith(prefix)).toList());
        for (var entry : new HashMap<>(stale).entrySet()) {
            if (entry.getKey().substring(URL_PREFIX.length()).startsWith(prefix)) {
                urls.add(entry.getKey());
                stale.put(entry.getKey(), entry.getValue() - 1);
                if (entry.getValue() - 1 <= 0) {
                    stale.remove(entry.getKey());
                }
            }
        }
        return ListQueuesResponse.builder().queueUrls(urls).build();
    }

    @Override
    public String serviceName() {
        return "sqs";
    }

    @Override
    public void close() {
    }
}
