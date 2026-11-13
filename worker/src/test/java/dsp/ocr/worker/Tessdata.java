package dsp.ocr.worker;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;

/**
 * Finds eng.traineddata for the tests that need it (decision 0014, design D6): first {@code tessdata/} at the
 * repository root (system property {@code tessdata.repo.dir}, set by surefire), then the environment variable
 * {@code TESSDATA_PREFIX}. If neither has it, the test is skipped with a message that names both.
 */
final class Tessdata {
    private Tessdata() {
    }

    static Path folderOrSkip() {
        String repoDir = System.getProperty("tessdata.repo.dir");
        String prefix = System.getenv("TESSDATA_PREFIX");
        if (repoDir != null && Files.isRegularFile(Path.of(repoDir, "eng.traineddata"))) {
            return Path.of(repoDir).normalize();
        }
        if (prefix != null && !prefix.isEmpty() && Files.isRegularFile(Path.of(prefix, "eng.traineddata"))) {
            return Path.of(prefix);
        }
        Assumptions.abort("eng.traineddata not found: looked in tessdata/ at the repository root (" + repoDir
                + ") and in the folder of TESSDATA_PREFIX (" + prefix + ")");
        throw new AssertionError("unreachable");
    }
}
