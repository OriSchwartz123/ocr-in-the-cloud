package dsp.ocr.worker;

import java.net.UnknownHostException;
import java.nio.channels.UnresolvedAddressException;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * The lists of permanent errors and transient errors of decision 0013, as code, in one place.
 * Anything that is on neither list is a transient error (0007).
 */
public final class ErrorClassifier {
    private ErrorClassifier() {
    }

    /** Classifies an HTTP status other than 200: 408, 429 and 5xx are transient, every other status is permanent. */
    public static ImageOutcome classifyStatus(int status) {
        if (status == 408 || status == 429 || (status >= 500 && status <= 599)) {
            return new ImageOutcome.TransientError("HTTP " + status);
        }
        return new ImageOutcome.PermanentError("HTTP " + status);
    }

    /**
     * Classifies an exception of the download. A host that does not exist is permanent; every other exception
     * (refused connection, timeout, connection lost, TLS failure, anything unknown) is transient.
     * The whole cause chain is checked, because the JDK wraps the exception differently in different versions.
     */
    public static ImageOutcome classifyException(Throwable error) {
        Map<Throwable, Boolean> seen = new IdentityHashMap<>();
        for (Throwable t = error; t != null && seen.put(t, true) == null; t = t.getCause()) {
            if (t instanceof UnresolvedAddressException || t instanceof UnknownHostException) {
                return new ImageOutcome.PermanentError("host not found");
            }
        }
        String message = error.getMessage();
        return new ImageOutcome.TransientError(error.getClass().getSimpleName() + (message == null ? "" : ": " + message));
    }
}
