package dsp.ocr.worker;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A {@link WorkerLog} that records every line, so that a test can check what was logged and at which level. */
final class RecordingLog implements WorkerLog {
    final List<String> infos = new CopyOnWriteArrayList<>();
    final List<String> warnings = new CopyOnWriteArrayList<>();
    final List<String> errors = new CopyOnWriteArrayList<>();
    final List<Throwable> causes = new CopyOnWriteArrayList<>();

    @Override
    public void info(String message) {
        infos.add(message);
    }

    @Override
    public void warn(String message) {
        warnings.add(message);
    }

    @Override
    public void error(String message) {
        errors.add(message);
    }

    @Override
    public void error(String message, Throwable cause) {
        errors.add(message);
        causes.add(cause);
    }

    /** Every line of every level, joined: for "no log line contains X". */
    String all() {
        return String.join("\n", infos) + "\n" + String.join("\n", warnings) + "\n" + String.join("\n", errors);
    }

    boolean anyContains(String text) {
        return all().contains(text);
    }
}
