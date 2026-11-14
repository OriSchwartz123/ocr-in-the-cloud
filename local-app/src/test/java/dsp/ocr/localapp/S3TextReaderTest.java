package dsp.ocr.localapp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dsp.ocr.common.FakeS3;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Storage;
import dsp.ocr.common.SummaryLine;
import dsp.ocr.common.SummaryLineCodec;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/** Tasks 4.1 and 4.2 of client-aws-wiring (design D4, D6), on FakeS3. */
class S3TextReaderTest {
    private static final String BUCKET = "bucket";

    @TempDir
    Path dir;

    private final FakeS3 s3 = new FakeS3();
    private final S3TextReader reader = new S3TextReader(new Storage(s3));

    private static S3Location at(String key) {
        return new S3Location(BUCKET, key);
    }

    // ---- 4.1

    @Test
    void hebrewAndEuroAreReturnedUnchanged() throws IOException {
        String text = "שלום עולם € 100";
        s3.put(BUCKET, "t", text.getBytes(StandardCharsets.UTF_8));
        assertEquals(Optional.of(text), reader.read(at("t")));
    }

    @Test
    void aMissingKeyGivesAnEmptyResult() throws IOException {
        s3.put(BUCKET, "other", new byte[] {'a'});
        assertEquals(Optional.empty(), reader.read(at("nothing")));
    }

    @Test
    void theByteFFIsAnIOExceptionAndNeverBecomesAReplacementCharacter() {
        s3.put(BUCKET, "t", new byte[] {'a', (byte) 0xFF, 'b'});
        assertThrows(IOException.class, () -> reader.read(at("t")));
    }

    @Test
    void anS3ExceptionBecomesAnIOExceptionThatNamesTheLocation() {
        s3.put(BUCKET, "tasks/x/t", new byte[] {'a'});
        S3Exception failure = TestErrors.s3Other();
        s3.failNext("getObject", failure);
        IOException e = assertThrows(IOException.class, () -> reader.read(at("tasks/x/t")));
        assertTrue(e.getMessage().contains("s3://bucket/tasks/x/t"), e.getMessage());
        assertSame(failure, e.getCause());
    }

    @Test
    void expiredCredentialsAreThrownUnchanged() {
        s3.put(BUCKET, "t", new byte[] {'a'});
        S3Exception expired = TestErrors.s3Expired();
        s3.failNext("getObject", expired);
        assertSame(expired, assertThrows(S3Exception.class, () -> reader.read(at("t"))));
    }

    // ---- 4.2

    private String summary(int... lines) {
        SummaryLineCodec codec = new SummaryLineCodec();
        StringBuilder text = new StringBuilder();
        for (int n : lines) {
            text.append(codec.encode(SummaryLine.success(n, "http://x/" + n, at("text" + n)))).append("\n");
        }
        return text.toString();
    }

    private void putTexts() {
        for (int n = 1; n <= 3; n++) {
            s3.put(BUCKET, "text" + n, ("text " + n).getBytes(StandardCharsets.UTF_8));
        }
    }

    private List<String> filesInDir() throws IOException {
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void anSdkFailureOnLine2IsOneTextUnreadableAndTheOtherLinesAreWritten() throws IOException {
        putTexts();
        Path out = dir.resolve("out.html");
        FailingOnSecondRead failing = new FailingOnSecondRead(reader, s3, TestErrors.s3Other());
        HtmlOutput.build(new BufferedReader(new StringReader(summary(1, 2, 3))), failing, out);
        String html = Files.readString(out, StandardCharsets.UTF_8);
        assertTrue(html.contains("<p><img src=\"http://x/1\"><br>text 1</p>"));
        assertTrue(html.contains("<p>http://x/2 text unreadable</p>"));
        assertTrue(html.contains("<p><img src=\"http://x/3\"><br>text 3</p>"));
    }

    @Test
    void expiredCredentialsOnLine2StopTheBuildAndLeaveNothingBehind() throws IOException {
        putTexts();
        Path out = dir.resolve("out.html");
        FailingOnSecondRead failing = new FailingOnSecondRead(reader, s3, TestErrors.s3Expired());
        assertThrows(S3Exception.class,
                () -> HtmlOutput.build(new BufferedReader(new StringReader(summary(1, 2, 3))), failing, out));
        assertFalse(Files.exists(out));
        assertEquals(List.of(), filesInDir());
    }

    @Test
    void expiredCredentialsLeaveAnExistingOutputFileUnchanged() throws IOException {
        putTexts();
        Path out = dir.resolve("out.html");
        Files.writeString(out, "old");
        FailingOnSecondRead failing = new FailingOnSecondRead(reader, s3, TestErrors.s3Expired());
        assertThrows(S3Exception.class,
                () -> HtmlOutput.build(new BufferedReader(new StringReader(summary(1, 2, 3))), failing, out));
        assertEquals("old", Files.readString(out));
        assertEquals(List.of("out.html"), filesInDir());
    }

    /** Arms the fake just before the read of the second text, so that exactly that read fails. */
    private static final class FailingOnSecondRead implements TextReader {
        private final TextReader inner;
        private final FakeS3 s3;
        private final AwsServiceException failure;
        private int reads;

        FailingOnSecondRead(TextReader inner, FakeS3 s3, AwsServiceException failure) {
            this.inner = inner;
            this.s3 = s3;
            this.failure = failure;
        }

        @Override
        public Optional<String> read(S3Location location) throws IOException {
            if (++reads == 2) {
                s3.failNext("getObject", failure);
            }
            return inner.read(location);
        }
    }
}
