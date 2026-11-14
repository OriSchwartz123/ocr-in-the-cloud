package dsp.ocr.manager;

import java.time.Instant;

/**
 * Where the manager gets its launch time (0008, 0022): the moment after which a {@code terminate} message that was sent
 * counts as sent after the launch. One interface, so that the rule and its tests are the same wherever the manager
 * runs. In {@code manager-core} the one source is the start of the process, by the computer's clock; {@code ec2-deployment}
 * adds the launch time of the manager's instance, by the AWS clock, as 0008 names it.
 */
@FunctionalInterface
interface LaunchTime {
    Instant get();

    /** The launch time is the moment this method is called, which the manager does at the start of its run. */
    static LaunchTime startOfTheProcess() {
        Instant start = Instant.now();
        return () -> start;
    }
}
