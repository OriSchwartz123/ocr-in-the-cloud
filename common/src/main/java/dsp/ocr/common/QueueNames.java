package dsp.ocr.common;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The names of the queues that depend on a prefix (decision 0001). The product uses {@link #SYSTEM}; the AWS tests use
 * a prefix of their own, so they never touch the real queues. Every class that needs a name gets a QueueNames.
 */
public record QueueNames(String prefix) {
    /** SQS limit for the name of a queue. */
    static final int MAX_NAME_LENGTH = 80;
    private static final String RESPONSE_PART = "-response-";
    private static final int UUID_LENGTH = 36;
    private static final Pattern VALID_PREFIX = Pattern.compile("[A-Za-z0-9_-]+");

    /** The names of the real system. Declared after the constants above, which the constructor uses. */
    public static final QueueNames SYSTEM = new QueueNames("dsp-ocr");

    public QueueNames {
        if (prefix == null || !VALID_PREFIX.matcher(prefix).matches()) {
            throw new IllegalArgumentException("queue name prefix must be non-empty and contain only letters, digits, - and _");
        }
        // The longest name is the response queue's; checking it checks them all.
        int longest = prefix.length() + RESPONSE_PART.length() + UUID_LENGTH;
        if (longest > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("queue name prefix '" + prefix + "' makes a name of " + longest
                    + " characters; SQS allows " + MAX_NAME_LENGTH);
        }
    }

    public String input() {
        return prefix + "-input";
    }

    public String response(UUID taskId) {
        return prefix + RESPONSE_PART + taskId;
    }

    /** The worker queue of a manager: {@code <prefix>-worker-<manager ID>} (0001). Shorter than a response queue's name. */
    public String worker(UUID managerId) {
        return prefix + "-worker-" + managerId;
    }

    /** The results queue of a manager: {@code <prefix>-results-<manager ID>} (0001). Shorter than a response queue's name. */
    public String results(UUID managerId) {
        return prefix + "-results-" + managerId;
    }
}
