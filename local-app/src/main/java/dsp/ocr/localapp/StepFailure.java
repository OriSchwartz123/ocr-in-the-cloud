package dsp.ocr.localapp;

/**
 * A step of the run failed (design D1, D5). {@code what} says what failed and {@code reason} why; together they are
 * the one message line {@code Error: <what>: <reason>.}. The SDK exception, if any, is the cause.
 */
final class StepFailure extends RuntimeException {
    private final String what;
    private final String reason;

    StepFailure(String what, String reason, Throwable cause) {
        super(what + ": " + reason, cause);
        this.what = what;
        this.reason = reason;
    }

    String what() {
        return what;
    }

    String reason() {
        return reason;
    }
}
