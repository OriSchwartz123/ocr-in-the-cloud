package dsp.ocr.common;

import java.util.UUID;

/** Validation helpers shared by the message records. Each failure is a {@link MessageFormatException}. */
final class Checks {
    private Checks() {
    }

    static UUID requireId(String field, UUID value) {
        if (value == null) {
            throw new MessageFormatException(field + " is required");
        }
        return value;
    }

    static String requireText(String field, String value) {
        if (value == null || value.isEmpty()) {
            throw new MessageFormatException(field + " must not be empty");
        }
        return value;
    }

    static int requireAtLeastOne(String field, int value) {
        if (value < 1) {
            throw new MessageFormatException(field + " must be at least 1, but was " + value);
        }
        return value;
    }

    static S3Location requireLocation(String field, S3Location value) {
        if (value == null) {
            throw new MessageFormatException(field + " is required");
        }
        return value;
    }
}
