package dsp.ocr.common;

/** The log line of decision 0012 for a message that fails to decode. A pure function, so it is tested without SQS. */
public final class DecodeFailure {
    /** The body is cut to this many characters in the log. */
    public static final int MAX_BODY_CHARS = 500;

    private DecodeFailure() {
    }

    public static String logLine(String queueName, String sqsMessageId, Exception error, String body) {
        String shownBody = body == null ? "null"
                : body.length() <= MAX_BODY_CHARS ? body : body.substring(0, MAX_BODY_CHARS);
        return "message failed to decode: queue=" + queueName + " sqsMessageId=" + sqsMessageId
                + " error=" + error.getMessage() + " body=" + shownBody;
    }
}
