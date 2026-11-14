package dsp.ocr.worker;

/**
 * The time in milliseconds that one processing of an image took in its two steps, for the log line of the image (0024).
 * {@code ocrMillis} is {@link #NOT_RUN} when the OCR did not start, because the download had failed.
 */
record ImageTimes(long downloadMillis, long ocrMillis) {
    static final long NOT_RUN = -1;
    /** What a handler logs when it was not given the times, as in a test that replaces the processor with a lambda. */
    static final ImageTimes UNKNOWN = new ImageTimes(NOT_RUN, NOT_RUN);

    /** The text of the line: {@code download 12 ms, ocr 340 ms}, with {@code no ocr} for an OCR that did not run. */
    String describe() {
        String download = downloadMillis == NOT_RUN ? "download unknown" : "download " + downloadMillis + " ms";
        String ocr = ocrMillis == NOT_RUN ? "no ocr" : "ocr " + ocrMillis + " ms";
        return download + ", " + ocr;
    }
}
