package dsp.ocr.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.util.concurrent.ExecutionException;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ErrorClassifierTest {
    @ParameterizedTest
    @ValueSource(ints = {408, 429, 500, 502, 503, 504})
    void transientStatuses(int status) {
        assertInstanceOf(ImageOutcome.TransientError.class, ErrorClassifier.classifyStatus(status));
    }

    @ParameterizedTest
    @ValueSource(ints = {204, 301, 400, 401, 403, 404, 410})
    void permanentStatuses(int status) {
        assertEquals(new ImageOutcome.PermanentError("HTTP " + status), ErrorClassifier.classifyStatus(status));
    }

    @Test
    void unresolvedAddressUnderConnectExceptionIsHostNotFound() {
        ConnectException e = new ConnectException();
        e.initCause(new UnresolvedAddressException());
        assertEquals(new ImageOutcome.PermanentError("host not found"), ErrorClassifier.classifyException(e));
    }

    @Test
    void unknownHostInsideExecutionExceptionIsHostNotFound() {
        ExecutionException e = new ExecutionException(new IOException("wrapped", new UnknownHostException("x.invalid")));
        assertEquals(new ImageOutcome.PermanentError("host not found"), ErrorClassifier.classifyException(e));
    }

    @Test
    void plainConnectExceptionIsTransient() {
        assertInstanceOf(ImageOutcome.TransientError.class, ErrorClassifier.classifyException(new ConnectException("refused")));
    }

    @Test
    void otherExceptionsAreTransient() {
        Throwable[] errors = {new HttpConnectTimeoutException("t"), new HttpTimeoutException("t"),
                new IOException("Connection reset"), new EOFException(), new SSLHandshakeException("tls"),
                new IllegalStateException("unknown")};
        for (Throwable error : errors) {
            assertInstanceOf(ImageOutcome.TransientError.class, ErrorClassifier.classifyException(error), error.toString());
        }
    }

    @Test
    void cyclicCauseChainDoesNotLoop() {
        Exception a = new Exception("a");
        Exception b = new Exception("b", a);
        a.initCause(b);
        assertInstanceOf(ImageOutcome.TransientError.class, ErrorClassifier.classifyException(a));
    }
}
