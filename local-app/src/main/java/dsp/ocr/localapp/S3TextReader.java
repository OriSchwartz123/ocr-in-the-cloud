package dsp.ocr.localapp;

import dsp.ocr.common.AwsErrors;
import dsp.ocr.common.S3Location;
import dsp.ocr.common.Storage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Reads one extracted text from S3 (design D4, 0018, 0020). The whole object is read before it is decoded, because a
 * text is small. Invalid UTF-8 is reported and never replaced.
 */
final class S3TextReader implements TextReader {
    private final Storage storage;

    S3TextReader(Storage storage) {
        this.storage = storage;
    }

    @Override
    public Optional<String> read(S3Location location) throws IOException {
        byte[] bytes;
        try {
            Optional<byte[]> object = storage.readBytes(location);
            if (object.isEmpty()) {
                return Optional.empty();
            }
            bytes = object.get();
        } catch (RuntimeException e) {
            if (AwsErrors.isCredentialsOrAccessFailure(e)) {
                throw e;   // expired or refused: not an IOException: HtmlReport does not catch it, so the whole build stops
            }
            throw new IOException("cannot read the text at s3://" + location.bucket() + "/" + location.key() + ": " + e, e);
        }
        // A new decoder for each text: a decoder keeps state. REPORT makes invalid bytes an exception.
        // CharacterCodingException is an IOException, so HtmlReport shows the line as "text unreadable".
        return Optional.of(StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString());
    }
}
