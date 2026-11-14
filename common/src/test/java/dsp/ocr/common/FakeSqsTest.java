package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;
import software.amazon.awssdk.services.sqs.model.DeleteMessageRequest;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import software.amazon.awssdk.services.sqs.model.QueueDoesNotExistException;
import software.amazon.awssdk.services.sqs.model.QueueNameExistsException;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageRequest;
import software.amazon.awssdk.services.sqs.model.SendMessageRequest;
import software.amazon.awssdk.services.sqs.model.ChangeMessageVisibilityRequest;

/** The fake is test code that other tests trust, so it has tests of its own (task 4.2). */
class FakeSqsTest {
    private final FakeSqs sqs = new FakeSqs();

    private String queue(String name) {
        return sqs.createQueue(CreateQueueRequest.builder().queueName(name).build()).queueUrl();
    }

    private Message receive(String url) {
        var response = sqs.receiveMessage(ReceiveMessageRequest.builder().queueUrl(url)
                .messageSystemAttributeNames(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT).build());
        return response.messages().isEmpty() ? null : response.messages().get(0);
    }

    @Test
    void receivedMessageIsHiddenUntilDeleted() {
        String url = queue("q");
        sqs.sendMessage(SendMessageRequest.builder().queueUrl(url).messageBody("a").build());
        Message first = receive(url);
        assertEquals("a", first.body());
        assertEquals(null, receive(url));
        sqs.deleteMessage(DeleteMessageRequest.builder().queueUrl(url).receiptHandle(first.receiptHandle()).build());
        sqs.makeAllVisible(url);
        assertEquals(null, receive(url));
        assertEquals(0, sqs.messageCount(url));
    }

    @Test
    void releaseMakesTheMessageVisibleAndTheCountGoesUp() {
        String url = queue("q");
        sqs.sendMessage(SendMessageRequest.builder().queueUrl(url).messageBody("a").build());
        Message first = receive(url);
        assertEquals("1", first.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT));
        sqs.changeMessageVisibility(ChangeMessageVisibilityRequest.builder().queueUrl(url)
                .receiptHandle(first.receiptHandle()).visibilityTimeout(0).build());
        Message second = receive(url);
        assertEquals("2", second.attributes().get(MessageSystemAttributeName.APPROXIMATE_RECEIVE_COUNT));
        assertEquals(first.messageId(), second.messageId());
    }

    @Test
    void aMessageSentAtASetTimeIsReceivedWithThatTimeOnlyWhenAsked() {
        String url = queue("q");
        sqs.setClock(java.time.Clock.fixed(java.time.Instant.parse("2026-11-14T10:15:30.123Z"), java.time.ZoneOffset.UTC));
        sqs.sendMessage(SendMessageRequest.builder().queueUrl(url).messageBody("a").build());
        var asked = sqs.receiveMessage(ReceiveMessageRequest.builder().queueUrl(url)
                .messageSystemAttributeNames(MessageSystemAttributeName.SENT_TIMESTAMP).build()).messages().get(0);
        assertEquals("1794651330123", asked.attributes().get(MessageSystemAttributeName.SENT_TIMESTAMP));
        sqs.makeAllVisible(url);
        Message notAsked = receive(url);
        assertEquals(null, notAsked.attributes().get(MessageSystemAttributeName.SENT_TIMESTAMP));
    }

    @Test
    void anExtensionOfAMessageThatIsVisibleAgainFailsAndDoesNotHideItAgain() {
        String url = queue("q");
        sqs.sendMessage(SendMessageRequest.builder().queueUrl(url).messageBody("a").build());
        Message first = receive(url);
        sqs.makeAllVisible(url); // as if the visibility timeout had passed

        var error = assertThrows(software.amazon.awssdk.awscore.exception.AwsServiceException.class,
                () -> sqs.changeMessageVisibility(ChangeMessageVisibilityRequest.builder().queueUrl(url)
                        .receiptHandle(first.receiptHandle()).visibilityTimeout(60).build()));

        assertEquals("MessageNotInflight", error.awsErrorDetails().errorCode());
        assertEquals("a", receive(url).body(), "the message is still visible, and a receive finds it");
    }

    @Test
    void positiveVisibilityKeepsTheMessageHidden() {
        String url = queue("q");
        sqs.sendMessage(SendMessageRequest.builder().queueUrl(url).messageBody("a").build());
        Message first = receive(url);
        sqs.changeMessageVisibility(ChangeMessageVisibilityRequest.builder().queueUrl(url)
                .receiptHandle(first.receiptHandle()).visibilityTimeout(60).build());
        assertEquals(null, receive(url));
    }

    @Test
    void queueCreatedTwiceWithTheSameAttributesIsOneQueue() {
        CreateQueueRequest request = CreateQueueRequest.builder().queueName("q")
                .attributes(Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, "60")).build();
        assertEquals(sqs.createQueue(request).queueUrl(), sqs.createQueue(request).queueUrl());
        assertEquals(1, sqs.queueUrls().size());
    }

    @Test
    void queueCreatedWithOtherAttributesThrows() {
        queue("q");
        assertThrows(QueueNameExistsException.class, () -> sqs.createQueue(CreateQueueRequest.builder().queueName("q")
                .attributes(Map.of(QueueAttributeName.VISIBILITY_TIMEOUT, "60")).build()));
    }

    @Test
    void anExceptionSetForTheNextCallIsThrownOnce() {
        String url = queue("q");
        RuntimeException error = new IllegalStateException("boom");
        sqs.failNext("sendMessage", error);
        SendMessageRequest request = SendMessageRequest.builder().queueUrl(url).messageBody("a").build();
        assertSame(error, assertThrows(IllegalStateException.class, () -> sqs.sendMessage(request)));
        sqs.sendMessage(request);
        assertEquals(1, sqs.messageCount(url));
    }

    @Test
    void aMissingQueueThrowsQueueDoesNotExist() {
        assertThrows(QueueDoesNotExistException.class, () -> sqs.sendMessage(
                SendMessageRequest.builder().queueUrl("https://sqs.fake.amazonaws.com/000000000000/none").messageBody("a").build()));
    }

    @Test
    void methodsThatAreNotImplementedFailLoudly() {
        assertThrows(java.lang.UnsupportedOperationException.class, () -> sqs.purgeQueue(r -> r.queueUrl("x")));
        assertTrue(true);
    }
}
