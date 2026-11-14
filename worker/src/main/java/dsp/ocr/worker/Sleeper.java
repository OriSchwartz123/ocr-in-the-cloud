package dsp.ocr.worker;

import java.time.Duration;

/** A pause. The product sleeps; the tests record the pause and do not wait (design D6, as in the client's loop, 0020). */
@FunctionalInterface
interface Sleeper {
    Sleeper THREAD = duration -> Thread.sleep(duration.toMillis());

    void sleep(Duration duration) throws InterruptedException;
}
