package dsp.ocr.localapp;

import dsp.ocr.common.Instances;
import java.util.List;

/**
 * The scope of the cleanup in the tests against AWS (cleanup-script, safety rule 4): the names and the tag of one test
 * run, never the system's. It refuses to build a scope that could match the real system.
 */
final class TestCleanupScope {
    private TestCleanupScope() {
    }

    /** {@code runPrefix} is {@code dsp-ocr-test-<run ID>}; the bucket of the settings is the run's own bucket. */
    static CleanupRun.Scope forRun(String runPrefix, String runId, String bucket, String testBucketPrefix) {
        for (String name : List.of(runPrefix, bucket, testBucketPrefix)) {
            if (!name.startsWith("dsp-ocr-test-") || name.length() <= "dsp-ocr-test-".length()) {
                throw new IllegalArgumentException("a test scope must carry a run ID, not '" + name + "'");
            }
        }
        if (runId.isBlank()) {
            throw new IllegalArgumentException("a test scope needs a run ID");
        }
        return new CleanupRun.Scope(instances -> instances.withTag(Instances.TEST_RUN, List.of(runId), false),
                runPrefix, bucket, testBucketPrefix);
    }
}
