package dsp.ocr.localapp;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Writes the output file through a temporary file in the same folder, and renames it when it is complete, so that a
 * crash never leaves a half-written output file (design D7, 0019). Knows nothing about HTML.
 */
final class OutputFile {
    /** The content to write; like a Consumer, but it may throw an IOException. */
    @FunctionalInterface
    interface Content {
        void writeTo(Writer out) throws IOException;
    }

    /** Deletes the temporary file. A seam, so that a test can make the deletion fail (design D4). */
    @FunctionalInterface
    interface TempFileDeleter {
        void delete(Path temp) throws IOException;
    }

    private OutputFile() {
    }

    static void write(Path output, Content content) throws IOException {
        write(output, content, Files::deleteIfExists);
    }

    static void write(Path output, Content content, TempFileDeleter deleter) throws IOException {
        Path folder = output.toAbsolutePath().getParent();
        if (folder == null || !Files.isDirectory(folder)) {
            throw new IOException("the folder of the output file does not exist: " + folder);
        }
        // In the same folder, so that the rename stays on the same disk and is one step.
        Path temp = Files.createTempFile(folder, "ocr-", ".tmp");
        try {
            try (BufferedWriter out = Files.newBufferedWriter(temp, Html.CHARSET)) {
                content.writeTo(out);
            }
            try {
                Files.move(temp, output, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                throw new IOException("the file system cannot rename the output file in one step: " + output, e);
            }
        } catch (Throwable failure) {
            // The error that caused the failure is the one to report. If the temporary file cannot be deleted either,
            // that second error is attached to it and not lost. After a successful rename there is nothing to delete.
            try {
                deleter.delete(temp);
            } catch (IOException deleteFailure) {
                failure.addSuppressed(deleteFailure);
            }
            throw failure;
        }
    }
}
