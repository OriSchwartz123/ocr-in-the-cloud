package dsp.ocr.common;

/**
 * A message received and decoded from a queue: the message, the receipt handle that deletes or releases it, its SQS
 * message ID (for logs) and how many times SQS has delivered it (0007).
 */
public record Received(Message message, String receiptHandle, String sqsMessageId, int receiveCount) {
}
