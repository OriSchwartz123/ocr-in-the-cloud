package dsp.ocr.common;

import java.time.Instant;

/**
 * A message received and decoded from a queue: the message, the receipt handle that deletes or releases it, its SQS
 * message ID (for logs), how many times SQS has delivered it (0007) and the time SQS accepted it, by the AWS clock
 * (0008).
 */
public record Received(Message message, String receiptHandle, String sqsMessageId, int receiveCount, Instant sentTime) {
}
