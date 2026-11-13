package dsp.ocr.localapp;

import dsp.ocr.common.S3Location;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * Stands in for S3 in tests (P1): reads {@code <root>/<bucket>/<key>}. Files.readString reports bytes that are not
 * valid UTF-8 as an IOException and never replaces them, as 0018 requires of every TextReader (design D5).
 */
final class LocalFolderTextReader implements TextReader {
    private final Path root;

    LocalFolderTextReader(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public Optional<String> read(S3Location location) throws IOException {
        Path path = root.resolve(location.bucket()).resolve(location.key()).normalize();
        if (!path.startsWith(root)) {
            throw new IOException("the key leads outside the root folder: " + location);
        }
        if (!Files.isRegularFile(path)) {
            return Optional.empty();
        }
        return Optional.of(Files.readString(path, StandardCharsets.UTF_8));
    }
}
