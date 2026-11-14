package dsp.ocr.worker;

import dsp.ocr.common.Log;
import org.slf4j.Logger;

/** Where the worker's classes log. The product logs through SLF4J; the tests record the lines (design D8). */
interface WorkerLog extends Log {
    static WorkerLog of(Logger logger) {
        return new WorkerLog() {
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
