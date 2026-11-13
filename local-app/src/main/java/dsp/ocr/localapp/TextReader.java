package dsp.ocr.localapp;

import dsp.ocr.common.S3Location;
import java.io.IOException;
import java.util.Optional;

/**
 * Reads one extracted text by its S3 location (0006). An empty result means there is no object at the location
 * ({@code text missing}, 0018). Any other failure, including bytes that are not valid UTF-8, is an
 * {@link IOException} ({@code text unreadable}, 0018). Invalid bytes must be reported, never replaced.
 */
public interface TextReader {
    Optional<String> read(S3Location location) throws IOException;
}
