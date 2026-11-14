package dsp.ocr.common;

import org.slf4j.Logger;

/**
 * Where the shared classes that run on threads log (0022). A component logs through SLF4J; its tests record the lines.
 * The worker's own {@code WorkerLog} extends it.
 */
public interface Log {
    void info(String message);

    void warn(String message);

    void error(String message);

    void error(String message, Throwable cause);

    /** A log that writes to the given SLF4J logger. */
    static Log of(Logger logger) {
        return new Log() {
            @Override
            public void info(String message) {
                logger.info(message);
            }

            @Override
            public void warn(String message) {
                logger.warn(message);
            }

            @Override
            public void error(String message) {
                logger.error(message);
            }

            @Override
            public void error(String message, Throwable cause) {
                logger.error(message, cause);
            }
        };
    }
}
