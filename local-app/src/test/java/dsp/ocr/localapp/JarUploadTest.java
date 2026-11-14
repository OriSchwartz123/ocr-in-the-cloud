package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeS3;
import dsp.ocr.common.Storage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Task 3.3 (0009, "Uploading the JARs"): upload what is missing or different, by size and ETag, and nothing else. */
class JarUploadTest {
    @TempDir
    Path folder;

    private final FakeS3 s3 = new FakeS3();
    private JarUpload upload;

    @BeforeEach
    void setUp() throws IOException {
        s3.createBucket(r -> r.bucket("b"));
        Files.write(folder.resolve("manager.jar"), "manager version 1".getBytes(StandardCharsets.UTF_8));
        Files.write(folder.resolve("worker.jar"), "worker version 1".getBytes(StandardCharsets.UTF_8));
        upload = new JarUpload(new Storage(s3), "b", folder);
    }

    @Test
    void bothJarsAreUploadedWhenTheFolderIsEmpty() {
        List<String> uploaded = upload.uploadIfNeeded();
        assertEquals(List.of("manager.jar", "worker.jar"), uploaded);
        assertArrayEquals("manager version 1".getBytes(StandardCharsets.UTF_8), s3.bytes("b", "jars/manager.jar"));
        assertArrayEquals("worker version 1".getBytes(StandardCharsets.UTF_8), s3.bytes("b", "jars/worker.jar"));
    }

    @Test
    void nothingIsUploadedWhenBothAreTheSame() {
        upload.uploadIfNeeded();
        s3.putRequests.clear();
        assertTrue(upload.uploadIfNeeded().isEmpty());
        assertTrue(s3.putRequests.isEmpty());
    }

    @Test
    void aDifferentSizeIsUploaded() throws IOException {
        upload.uploadIfNeeded();
        Files.write(folder.resolve("worker.jar"), "worker version 22".getBytes(StandardCharsets.UTF_8));
        assertEquals(List.of("worker.jar"), upload.uploadIfNeeded());
        assertArrayEquals("worker version 22".getBytes(StandardCharsets.UTF_8), s3.bytes("b", "jars/worker.jar"));
    }

    @Test
    void theSameSizeWithADifferentContentIsUploadedBecauseOfTheEtag() throws IOException {
        upload.uploadIfNeeded();
        Files.write(folder.resolve("manager.jar"), "manager version 2".getBytes(StandardCharsets.UTF_8));   // 17 bytes, as before
        assertEquals(List.of("manager.jar"), upload.uploadIfNeeded());
        assertArrayEquals("manager version 2".getBytes(StandardCharsets.UTF_8), s3.bytes("b", "jars/manager.jar"));
    }

    @Test
    void aJarThatIsMissingInS3IsUploadedAndTheOtherIsNot() {
        upload.uploadIfNeeded();
        s3.deleteObjects(r -> r.bucket("b").delete(d -> d.objects(o -> o.key("jars/worker.jar"))));
        s3.putRequests.clear();
        assertEquals(List.of("worker.jar"), upload.uploadIfNeeded());
        assertEquals(1, s3.putRequests.size());
    }

    @Test
    void aMissingLocalJarFailsBeforeAnythingIsUploaded() throws IOException {
        Files.delete(folder.resolve("worker.jar"));
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> upload.uploadIfNeeded());
        assertTrue(error.getMessage().contains("worker.jar"), error.getMessage());
        assertTrue(error.getMessage().contains(folder.toString()), error.getMessage());
        assertTrue(s3.putRequests.isEmpty());   // manager.jar was there, and still was not uploaded
    }

    @Test
    void aFailedHeadReachesTheCaller() {
        s3.failNext("headObject", software.amazon.awssdk.core.exception.SdkClientException.create("no route"));
        assertThrows(software.amazon.awssdk.core.exception.SdkClientException.class, () -> upload.uploadIfNeeded());
    }
}
