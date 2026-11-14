package dsp.ocr.worker;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/** A fake OCR engine for the tests of the loop: returns a text, or runs the given action first (to wait or to throw). */
final class FakeEngine implements Engine {
    interface Action {
        String recognize(Path image) throws ImageError;
    }

    final AtomicBoolean closed = new AtomicBoolean();
    private final Action action;

    FakeEngine(String text) {
        this(image -> text);
    }

    FakeEngine(Action action) {
        this.action = action;
    }

    @Override
    public String recognize(Path image) throws ImageError {
        return action.recognize(image);
    }

    @Override
    public void close() {
        closed.set(true);
    }
}
