package dsp.ocr.common;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** A {@link Log} that records every line, so that a test can check what was logged and at which level. */
public final class RecordingLog implements Log {
    public final List<String> infos = new CopyOnWriteArrayList<>();
    public final List<String> warnings = new CopyOnWriteArrayList<>();
    public final List<String> errors = new CopyOnWriteArrayList<>();
    public final List<Throwable> causes = new CopyOnWriteArrayList<>();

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
    public String all() {
        return String.join("\n", infos) + "\n" + String.join("\n", warnings) + "\n" + String.join("\n", errors);
    }

    public boolean anyContains(String text) {
        return all().contains(text);
    }
}
