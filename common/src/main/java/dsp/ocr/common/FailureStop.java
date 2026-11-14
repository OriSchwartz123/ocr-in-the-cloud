package dsp.ocr.common;

/**
 * The reaction of a component to a failure that will not change (0021, 0022): a missing queue, expired credentials or a
 * permanent access failure. The worker's {@code WorkerStop} and the manager's {@code ManagerStop} implement it; the
 * {@link Extender} calls it for a failed extension.
 */
public interface FailureStop {
    /**
     * Signals a stop if the exception is a failure that will not change, and says whether it did. An error of a receipt
     * handle is never one (0021).
     */
    boolean stopIfWillNotChange(Throwable error);

    /** The reason of the stop, or null if the component was not stopped. */
    String reason();
}
