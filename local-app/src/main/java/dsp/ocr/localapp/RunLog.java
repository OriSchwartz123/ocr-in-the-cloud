package dsp.ocr.localapp;

import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Where the run's log lines go: the logger in the product, a recording list in the tests. */
record RunLog(Consumer<String> info, Consumer<String> warn, Consumer<String> error) {
    private static final Logger LOG = LoggerFactory.getLogger(TaskRun.class);

    static final RunLog SLF4J = new RunLog(LOG::info, LOG::warn, LOG::error);
}
