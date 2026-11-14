package dsp.ocr.worker;

/** An OCR engine that is closed when its thread ends. An interface so that the tests of the loop can use a fake. */
interface Engine extends TextRecognizer, AutoCloseable {
    @Override
    void close();
}
