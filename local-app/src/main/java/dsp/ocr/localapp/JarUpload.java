package dsp.ocr.localapp;

import dsp.ocr.common.S3Location;
import dsp.ocr.common.Storage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Uploads {@code manager.jar} and {@code worker.jar} from the folder of the client's own JAR to the {@code jars} folder of
 * the bucket, each only when it is missing there or differs (0009, "Uploading the JARs"). "Differs" is the size and the
 * ETag: an object uploaded in one part has the MD5 of its content as its ETag, so no download is needed. Both local files
 * are checked before anything is uploaded, so a missing one never leaves a half-updated pair.
 */
final class JarUpload {
    static final List<String> JARS = List.of("manager.jar", "worker.jar");

    private final Storage storage;
    private final String bucket;
    private final Path folder;

    JarUpload(Storage storage, String bucket, Path folder) {
        this.storage = storage;
        this.bucket = bucket;
        this.folder = folder;
    }

    /** Returns the names of the JARs that were uploaded, in order. */
    List<String> uploadIfNeeded() {
        for (String jar : JARS) {
            if (!Files.isRegularFile(folder.resolve(jar))) {
                throw new IllegalStateException(jar + " was not found in " + folder + ", the folder of the client's JAR");
            }
        }
        List<String> uploaded = new ArrayList<>();
        for (String jar : JARS) {
            Path local = folder.resolve(jar);
            S3Location location = new S3Location(bucket, "jars/" + jar);
            if (needsUpload(local, location)) {
                storage.upload(location, local);
                uploaded.add(jar);
            }
        }
        return uploaded;
    }

    private boolean needsUpload(Path local, S3Location location) {
        var remote = storage.head(location);
        if (remote.isEmpty()) {
            return true;
        }
        try {
            return remote.get().size() != Files.size(local) || !remote.get().etag().equalsIgnoreCase(md5(local));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String md5(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] buffer = new byte[1 << 16];
            for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
                digest.update(buffer, 0, n);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
