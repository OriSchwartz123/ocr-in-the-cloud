package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;

/** Tasks 4.3 and 5.1, on FakeSqs. */
class QueuesTest {
    private static final UUID TASK = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    private static final Done DONE = new Done(TASK, new S3Location("bucket", "tasks/" + TASK + "/summary.txt"));

    private final FakeSqs sqs = new FakeSqs();
    private final List<String> errorLog = new ArrayList<>();
    private final Queues queues = new Queues(sqs, errorLog::add);

    // ---- messageCount (ec2-deployment, 0003): waiting and in-flight messages together

    @Test
    void messageCountOfAnEmptyQueueIsZero() {
        String url = queues.createQueue("dsp-ocr-test-count");
        assertEquals(0, queues.messageCount(url));
    }

    @Test
    void messageCountAddsTheWaitingAndTheInFlightMessages() {
        String url = queues.createQueue("dsp-ocr-test-count");
        for (int i = 0; i < 5; i++) {
            queues.send(url, DONE);
        }
        assertEquals(5, queues.messageCount(url));
        queues.receive(url, Done.class);   // one is now in flight: not visible, and still counted
        queues.receive(url, Done.class);
        assertEquals(5, queues.messageCount(url));
    }

    @Test
    void messageCountAsksForBothCountersAndNoOtherAttribute() {
        String url = queues.createQueue("dsp-ocr-test-count");
        queues.messageCount(url);
        var request = sqs.attributeRequests.get(0);
        assertEquals(List.of(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
                QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE), request.attributeNames());
    }

    @Test
    void messageCountOfAMissingQueueThrowsQueueDoesNotExist() {
        assertThrows(QueueDoesNotExistException.class, () -> queues.messageCount("https://sqs.fake.amazonaws.com/000000000000/none"));
    }

    // ---- findQueueUrl (client-aws-wiring, 3.1)

    @Test
    void findQueueUrlGivesTheUrlThatCreationReturned() {
        String url = queues.createInputQueue(QueueNames.SYSTEM);
        assertEquals(Optional.of(url), queues.findQueueUrl(QueueNames.SYSTEM.input()));
    }

    @Test
    void findQueueUrlOfAMissingQueueIsEmptyAndCreatesNothing() {
        assertEquals(Optional.empty(), queues.findQueueUrl(QueueNames.SYSTEM.input()));
        assertEquals(List.of(), sqs.queueUrls());
        assertEquals(0, sqs.createRequests.size());
    }

    @Test
    void findQueueUrlLetsOtherExceptionsThrough() {
        queues.createInputQueue(QueueNames.SYSTEM);
        RuntimeException failure = software.amazon.awssdk.core.exception.SdkClientException.create("network down");
        sqs.failNext("getQueueUrl", failure);
        assertSame(failure, assertThrows(RuntimeException.class, () -> queues.findQueueUrl(QueueNames.SYSTEM.input())));
    }

    // ---- create, send, delete, release, deleteQueue (4.3)

    @Test
    void inputQueueHasVisibilityTimeout60() {
        String url = queues.createInputQueue(QueueNames.SYSTEM);
        assertTrue(url.endsWith("/dsp-ocr-input"));
        assertEquals(Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, "60"), sqs.attributesOf(url));
        assertEquals(url, queues.createInputQueue(QueueNames.SYSTEM));
    }

    @Test
    void responseQueueHasNoAttributes() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        assertTrue(url.endsWith("/dsp-ocr-response-" + TASK));
        assertEquals(Map.of(), sqs.attributesOf(url));
    }

    @Test
    void sentMessageHasExactlyTheEncodedBody() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        queues.send(url, DONE);
        SendMessageRequest sent = sqs.sendRequests.get(0);
        assertEquals(new MessageCodec().encode(DONE), sent.messageBody());
        assertEquals(url, sent.queueUrl());
        assertNull(sent.delaySeconds());
        assertFalse(sent.hasMessageAttributes());
        assertFalse(sent.hasMessageSystemAttributes());
    }

    @Test
    void releaseLetsTheNextReceiveReturnTheMessage() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        queues.send(url, DONE);
        Received first = queues.receive(url, Done.class).orElseThrow();
        assertTrue(queues.receive(url, Done.class).isEmpty());
        queues.release(url, first.receiptHandle());
        assertEquals(0, sqs.visibilityRequests.get(0).visibilityTimeout());
        Received second = queues.receive(url, Done.class).orElseThrow();
        assertEquals(2, second.receiveCount());
    }

    @Test
    void setVisibilityKeepsTheMessageHidden() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        queues.send(url, DONE);
        Received first = queues.receive(url, Done.class).orElseThrow();
        queues.setVisibility(url, first.receiptHandle(), 60);
        assertEquals(60, sqs.visibilityRequests.get(0).visibilityTimeout());
        assertTrue(queues.receive(url, Done.class).isEmpty());
    }

    @Test
    void afterDeleteQueueASendThrowsQueueDoesNotExist() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        queues.deleteQueue(url);
        QueueDoesNotExistException error = assertThrows(QueueDoesNotExistException.class, () -> queues.send(url, DONE));
        assertTrue(AwsErrors.isQueueMissing(error));
    }

    // ---- receive (5.1)

    @Test
    void validMessageGivesReceivedWithItsDetails() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        queues.send(url, DONE);
        Received received = queues.receive(url, Done.class).orElseThrow();
        assertEquals(DONE, received.message());
        assertFalse(received.receiptHandle().isEmpty());
        assertFalse(received.sqsMessageId().isEmpty());
        assertEquals(1, received.receiveCount());
        queues.delete(url, received.receiptHandle());
        assertEquals(0, sqs.messageCount(url));
    }

    @Test
    void theSendTimeIsReturnedToTheMillisecondAndIsTheSameOnASecondReceive() {
        Instant sent = Instant.parse("2026-11-14T10:15:30.123Z");
        sqs.setClock(Clock.fixed(sent, ZoneOffset.UTC));
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        queues.send(url, DONE);
        Received first = queues.receive(url, Done.class).orElseThrow();
        queues.release(url, first.receiptHandle());
        Received second = queues.receive(url, Done.class).orElseThrow();
        assertEquals(sent, first.sentTime());
        assertEquals(sent, second.sentTime());
    }

    @Test
    void aMessageWithoutTheSendTimeIsABugAndThrows() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        queues.send(url, DONE);
        Queues withoutTime = new Queues(withoutSentTimestamp(sqs), errorLog::add);
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> withoutTime.receive(url, Done.class));
        assertTrue(error.getMessage().contains("SentTimestamp"), error.getMessage());
    }

    /** A client that answers like the fake but drops SentTimestamp from every message, as a broken service would. */
    private static software.amazon.awssdk.services.sqs.SqsClient withoutSentTimestamp(FakeSqs fake) {
        return (software.amazon.awssdk.services.sqs.SqsClient) java.lang.reflect.Proxy.newProxyInstance(
                QueuesTest.class.getClassLoader(), new Class<?>[] {software.amazon.awssdk.services.sqs.SqsClient.class},
                (proxy, method, args) -> {
                    Object result;
                    try {
                        result = method.invoke(fake, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                    if (result instanceof software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse response) {
                        return response.toBuilder().messages(response.messages().stream()
                                .map(m -> m.toBuilder().attributes(Map.of(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT,
                                        m.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT))).build())
                                .toList()).build();
                    }
                    return result;
                });
    }

    @Test
    void requestAsksForTwentySecondsOneMessageAndTheReceiveCount() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        queues.receive(url, Done.class);
        var request = sqs.receiveRequests.get(0);
        assertEquals(20, request.waitTimeSeconds());
        assertEquals(1, request.maxNumberOfMessages());
        assertEquals(List.of(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT, MessageSystemAttributeName.SENT_TIMESTAMP),
                request.messageSystemAttributeNames());
    }

    @Test
    void emptyQueueGivesEmptyResult() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        assertEquals(Optional.empty(), queues.receive(url, Done.class));
        assertTrue(errorLog.isEmpty());
    }

    @Test
    void undecodableBodiesAreLoggedDeletedAndGiveNothing() {
        String doneWithUnknownField = new MessageCodec().encode(DONE).replace("{", "{\"extra\":1,");
        String ocrResult = new MessageCodec().encode(
                OcrResult.error(TASK, 1, "http://x/y.png", "bad"));
        for (String body : List.of("hello", doneWithUnknownField, "null", ocrResult)) {
            errorLog.clear();
            String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
            sqs.sendMessage(SendMessageRequest.builder().queueUrl(url).messageBody(body).build());
            assertEquals(Optional.empty(), queues.receive(url, Done.class), body);
            assertEquals(0, sqs.messageCount(url), body);
            assertEquals(1, errorLog.size(), body);
            String line = errorLog.get(0);
            assertTrue(line.contains("queue=dsp-ocr-response-" + TASK), line);
            assertTrue(line.contains("sqsMessageId="), line);
            assertTrue(line.contains("error="), line);
            assertTrue(line.contains("body=" + body), line);
        }
    }

    @Test
    void longBodyIsLoggedWithItsFirst500CharactersOnly() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        String body = "x".repeat(10_000);
        sqs.sendMessage(SendMessageRequest.builder().queueUrl(url).messageBody(body).build());
        assertTrue(queues.receive(url, Done.class).isEmpty());
        assertTrue(errorLog.get(0).endsWith("body=" + "x".repeat(500)));
    }

    @Test
    void failingDeleteOfAnUndecodableMessageIsThrown() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        sqs.sendMessage(SendMessageRequest.builder().queueUrl(url).messageBody("hello").build());
        IllegalStateException error = new IllegalStateException("boom");
        sqs.failNext("deleteMessage", error);
        assertSame(error, assertThrows(IllegalStateException.class, () -> queues.receive(url, Done.class)));
    }

    @Test
    void failingReceiveIsThrown() {
        String url = queues.createResponseQueue(QueueNames.SYSTEM, TASK);
        IllegalStateException error = new IllegalStateException("boom");
        sqs.failNext("receiveMessage", error);
        assertSame(error, assertThrows(IllegalStateException.class, () -> queues.receive(url, Done.class)));
    }

    // ---- createWorkerQueue and createQueue (worker-loop, 3.2)

    @Test
    void theWorkerQueueHasTheVisibilityTimeoutOf60Seconds() {
        String url = queues.createWorkerQueue("dsp-ocr-manager1-worker");
        assertEquals("60", sqs.attributesOf(url).get(QueueAttributeName.VISIBILITY_TIMEOUT));
    }

    @Test
    void aQueueFromCreateQueueHasNoVisibilityAttribute() {
        String url = queues.createQueue("dsp-ocr-manager1-results");
        assertFalse(sqs.attributesOf(url).containsKey(QueueAttributeName.VISIBILITY_TIMEOUT));
    }

    @Test
    void creatingEitherQueueTwiceGivesTheSameUrl() {
        assertEquals(queues.createWorkerQueue("w"), queues.createWorkerQueue("w"));
        assertEquals(queues.createQueue("r"), queues.createQueue("r"));
    }

    // ---- the cleanup script (0008): listing by prefix, and a delete that ignores a queue that is gone

    @Test
    void urlsWithPrefixGivesTheQueuesWithThePrefixAndNoOther() {
        String input = queues.createQueue("dsp-ocr-input");
        String response = queues.createQueue("dsp-ocr-response-x");
        queues.createQueue("orders");
        assertEquals(List.of(input, response), queues.urlsWithPrefix("dsp-ocr-").stream().sorted().toList());
    }

    @Test
    void urlsWithPrefixOfNothingIsEmpty() {
        queues.createQueue("orders");
        assertTrue(queues.urlsWithPrefix("dsp-ocr-").isEmpty());
    }

    @Test
    void deleteQueueIfExistsDeletesAndIgnoresAQueueThatIsGone() {
        String url = queues.createQueue("dsp-ocr-input");
        queues.deleteQueueIfExists(url);
        assertFalse(sqs.queueExists(url));
        queues.deleteQueueIfExists(url);   // already gone: no exception
    }

    @Test
    void deleteQueueIfExistsStillThrowsOtherErrors() {
        String url = queues.createQueue("dsp-ocr-input");
        sqs.failNext("deleteQueue", AwsFailures.withCode("InternalError"));
        assertThrows(RuntimeException.class, () -> queues.deleteQueueIfExists(url));
    }
}
