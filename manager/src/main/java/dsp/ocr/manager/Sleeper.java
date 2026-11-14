package dsp.ocr.manager;

import java.time.Duration;

/** A pause. The product sleeps; the tests record the pause and do not wait (as in the worker and the client, 0020, 0021). */
@FunctionalInterface
interface Sleeper {
    Sleeper THREAD = duration -> Thread.sleep(duration.toMillis());

    void sleep(Duration duration) throws InterruptedException;
}
