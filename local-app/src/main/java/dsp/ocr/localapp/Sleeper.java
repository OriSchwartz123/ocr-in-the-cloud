package dsp.ocr.localapp;

import java.time.Duration;

/** A pause. The product sleeps; the tests record the pause and do not wait (design D1). */
@FunctionalInterface
interface Sleeper {
    Sleeper THREAD = duration -> Thread.sleep(duration.toMillis());

    void sleep(Duration duration) throws InterruptedException;
}
