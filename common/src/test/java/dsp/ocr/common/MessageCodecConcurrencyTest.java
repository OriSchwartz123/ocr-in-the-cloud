package dsp.ocr.common;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** One MessageCodec shared by many threads (design, "Scalability and threads"). */
class MessageCodecConcurrencyTest {
    @Test
    void sharedCodecEncodesAndDecodesFromManyThreads() throws Exception {
        MessageCodec codec = new MessageCodec();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int thread = t;
                Callable<Boolean> job = () -> {
                    for (int i = 1; i <= 500; i++) {
                        UUID id = UUID.randomUUID();
                        Message m = switch ((i + thread) % 3) {
                            case 0 -> new ImageTask(id, i, "http://x/" + thread + "/" + i);
                            case 1 -> OcrResult.success(id, i, "l" + i, new S3Location("b", "k" + i));
                            default -> new Terminate(id);
                        };
                        if (!m.equals(codec.decode(codec.encode(m)))) {
                            return false;
                        }
                    }
                    return true;
                };
                results.add(pool.submit(job));
            }
            for (Future<Boolean> f : results) {
                assertEquals(true, f.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
