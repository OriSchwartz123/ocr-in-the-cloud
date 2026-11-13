# Experiment: OCR library comparison

- Status: complete. Decision: 0010.
- Code: `spikes/ocr-comparison/` (a throwaway spike, not part of the product)
- Closed: "Which OCR library?" (Worker), decided in 0010

## Goal

Choose the worker's OCR library based on data. For each library: does it work, how long it takes to start and to process an image, how good the text is, how much memory it uses, how large the worker JAR becomes, and what has to be installed on the machine.

## Method

- A standalone Maven project (not a module of the main project), Java 17 (0009).
- One interface, `OcrEngine`: `init()` once, `recognize(File)` per image (returns text or throws), `close()` at the end. One implementation per library.
- Each library is its own Maven module, which produces its own JAR with all of its dependencies in `dist/`. The size of that JAR is what the worker would carry with that library. The `runner` module depends on all of them and produces the single runnable JAR, `dist/ocr-comparison.jar`.
- The runner reads the input file (default `samples/input-example.txt`) and downloads the first N links (default 5) once, to a temporary folder. All engines get exactly the same files.
- Every engine runs on every downloaded image, one engine after another, in the same JVM.
- Measured:
  - Engine start-up time (`init()`), once per engine.
  - Per image: recognition time, text length, the first 100 characters, and the exception if there was one.
  - Memory after each engine finished: heap used and heap committed (after a GC request), and the process RSS on Linux (from `/proc/self/status`), which includes native memory that the heap figure does not show.
  - The size of each JAR in `dist/`.
- Results are written to `spikes/ocr-comparison/results/ocr-comparison-<os>.md`, so the same run on Windows and on Linux produces two separate files.
- No AWS at this stage. The Linux run is planned on an EC2 instance, to measure the environment the worker will actually run in.

### Limits of the method

- Small sample: N images, and a single run per environment. Times are indications, not statistics.
- Memory is cumulative, because all engines share one JVM and native libraries stay loaded. To measure one engine alone: `--engines <name>`.
- Some links in the sample file are dead (HTTP 404). That is recorded in the downloads table, and those lines are not counted as OCR failures.
- Text quality is judged by eye from the first 100 characters. There is no reference text to compare against.

## Engines tested

| Engine | Version | How it works | Native code |
|---|---|---|---|
| Tess4J | 5.20.0 | Java wrapper (JNA) around the native Tesseract library | Tesseract 5.5.3 for Windows x64 is inside the JAR; on Linux it must be installed on the machine |
| bytedeco tesseract | 5.5.3-1.5.14 | Java bindings (JavaCPP) to the Tesseract C++ API | Inside the JAR, per platform; the spike includes Windows x64 and Linux x64 only |
| javaOCR | 1.0 | Pure Java, compares each character with training images | None |

Both Tesseract engines use the same Tesseract version (5.5.3), so the comparison between them is between the wrappers, not between OCR engines.

Both Tesseract engines need the language data file `eng.traineddata`. It is not in the repository (`tessdata/` and `*.traineddata` are ignored by git). The runner takes its folder from `--tessdata <folder>` or from the environment variable `TESSDATA_PREFIX`. Source: the official Tesseract repository, `https://github.com/tesseract-ocr/tessdata`, file `eng.traineddata`. The repositories `tessdata_fast` (smaller and faster, less accurate) and `tessdata_best` (more accurate, slower) are alternatives with the same file name.

## Findings known before the runs

- **Tess4J 5.20.0 requires Java 17.** It is compiled for Java 17 (class file version 61). This led to the Java 17 decision in 0009.
- **javaOCR needs training images.** Its `OCRScanner` recognizes a character only by comparing it with training images of that character (`TrainingImageLoader`, `addTrainingImages`), and the library ships no trained data. Training images for the fonts in our input cannot be provided easily, so per the spike's rules this was not worked around: its `init()` fails with an explanation, the failure appears in the results, and the other engines continue. As a result, javaOCR is not a practical option for arbitrary images from the internet.
- **Tess4J creates the native engine on every image.** `Tesseract.doOCR(File)` calls `init()` and releases the engine inside every call (checked in the bytecode of 5.20.0). So for Tess4J, `init()` is almost free, and the start-up cost appears in the time of every image. bytedeco creates the engine once and reuses it.
- **Tess4J on Linux depends on an installed Tesseract.** The Tess4J JAR contains native libraries for Windows only. On Linux, JNA looks for `libtesseract` on the machine. If it is missing, the result is an `UnsatisfiedLinkError` per image. Checked on Linux: it works with Tesseract 5.5.0 from the Ubuntu repository (see "Results: Linux").
- **bytedeco includes the native libraries.** Nothing needs to be installed on the machine except Java and `eng.traineddata`. The price is JAR size per platform.

## Asprise: why it was not tested

Asprise OCR for Java (`com.asprise.ocr:java-ocr-api`, versions 15.3.0.1 to 15.3.0.3 on Maven Central) was checked on paper only, without an implementation. Checked on 2026-11-13, on the vendor's site:

- The download is a trial: the page is titled "Download Java OCR Free Trial".
- The evaluation license grants one copy "for the sole purpose of testing and evaluating whether to purchase an ongoing license to the Software", and expires "thirty (30) days" after installation. Distributing the binaries requires being registered with the vendor as an authorized licensee. Decompiling and modifying are forbidden.
- The trial recognizes "normal fonts of English, Spanish, Portuguese, German and French". OCR-A, OCR-B and MICR need a separate download. Our sample input consists mostly of OCR-A and OCR-B font samples.
- Paid licenses are royalty-free: Lite $5,998 and Standard $9,998, both with "No multi-threading or multi-processing", and Enterprise $15,998.
- Not found on the vendor's pages: anything specific to version 15.3.0.3, anything about academic use, and whether the Maven artifact itself contains native libraries or downloads anything at runtime.

Why it was not tested: the evaluation license allows evaluation only, for 30 days, and not running in a deployed system. The trial does not cover the OCR-A and OCR-B fonts in our input, and a real license costs thousands of dollars.

Sources:
- https://asprise.com/royalty-free-library/java-ocr-for-windows-mac-linux-download.html (trial, languages, evaluation license)
- https://asprise.com/royalty-free-library/java-ocr-api-overview.html
- https://asprise.com/royalty-free-library/java-ocr-source-code-open-order.html (prices)

## How to run

From the repository root, after building with `mvn package` in `spikes/ocr-comparison`:

```
java -jar spikes/ocr-comparison/dist/ocr-comparison.jar [inputFile] [N] [--tessdata DIR] [--out DIR] [--engines tess4j,bytedeco,javaocr]
```

## Results: Windows

Environment: Windows 11 x64, 24 CPUs, Java 25 (Eclipse Adoptium) running the Java 17 build, `eng.traineddata` from `tesseract-ocr/tessdata`, 2026-11-13.

Raw results, in `spikes/ocr-comparison/results/`:

- `ocr-comparison-windows-all-engines-10.md`: all three engines in one JVM, the first 10 lines.
- `ocr-comparison-windows-tess4j.md`: Tess4J alone, all 24 lines.
- `ocr-comparison-windows-bytedeco.md`: bytedeco alone, all 24 lines.

The comparison below uses the two separate runs (see "Shared run versus separate runs").

### The sample input file

- 24 lines. 12 downloaded successfully: lines 1, 6, 7, 8, 13, 14, 15, 16, 20, 21, 22, 23.
- Two kinds of download failure:
  - `HTTP 404` (9 lines: 2, 4, 5, 9, 11, 12, 18, 19, 24).
  - `ConnectException`: the server did not accept the connection at all (3 lines: 3, 10, 17).
- Duplicate lines: the file contains only 10 distinct links. Line 9 repeats line 2, and line 10 repeats line 3. In fact, lines 9 to 15 repeat lines 2 to 8, and lines 17 to 22 repeat lines 3 to 8. Line 23 repeats line 16. The 10 distinct links are lines 1 to 8, 16 and 24.
- So the 12 successful lines are 5 distinct images (lines 1, 6, 7, 8 and 16), each processed one to three times.
- Consequence for the system: the same link can appear more than once in a request, and a dead link is a normal case, not a rare one. Both kinds of download failure must become an error line in the output.

### Quality

- Both Tesseract engines returned the same result on all 12 images: the same text length and the same first 100 characters. The spike records only the first 100 characters, so differences after them are not visible. This is expected, since both run Tesseract 5.5.3 with the same `eng.traineddata`.
- The absolute quality is mixed. Simple character tables come out mostly right (`ABCDEFGHIJKLM\nNOPARSTUVWXYZ\nabcdefghijklm...`), with typical mistakes in the OCR-A font (`0L2345L789` instead of `0123456789`). The comparison page on line 7 comes out mostly as noise. This is a property of Tesseract with the standard English model on these font sample images, not of the wrapper.
- javaOCR: `init()` failed, as expected (training images; see the findings above).

### Speed per image (each engine running alone)

| Image (lines) | Tess4J (ms) | bytedeco (ms) |
|---|---|---|
| 1 | 347 | 99 |
| 6, 13, 20 | 189, 190, 190 | 157, 120, 136 |
| 7, 14, 21 | 729, 711, 711 | 421, 374, 429 |
| 8, 15, 22 | 167, 161, 156 | 39, 61, 40 |
| 16, 23 | 647, 648 | 345, 226 |
| Init (once) | 8 | 273 |
| Total for 12 images | 4,846 | 2,447 |
| Average per image | 404 | 204 |

- bytedeco is about twice as fast per image. Including its slower `init()`, it processed all 12 images in 2,720 ms, against 4,854 ms for Tess4J.
- The explanation: Tess4J creates and destroys the native Tesseract engine inside every `doOCR()` call, which includes loading `eng.traineddata` (see the findings above). So its `init()` is almost free (8 ms), and it pays the start-up cost on every image. bytedeco pays it once in `init()` (273 ms) and reuses the engine.
- Not explained by that alone: the difference grows with the image (about 120 ms on the small image of line 8, about 300 to 400 ms on lines 7 and 16). A likely additional cause is the way the image is read: Tess4J reads it in Java (`ImageIO`) and converts it, while bytedeco reads it natively with Leptonica. This was not measured separately.
- For the worker, which processes many images with one engine, the cost per image matters more than the one-time `init()`.

### Memory (heap, each engine running alone)

| Engine | Heap used after the run (MB) | Heap committed (MB) |
|---|---|---|
| Tess4J | 13 | 216 |
| bytedeco | 11 | 112 |

- Both use little heap. Tess4J makes the JVM commit about twice as much heap, probably because of the Java-side image handling.
- **Native memory was not measured on Windows.** Tesseract allocates most of its memory outside the heap, so these figures do not show the real memory of the process. The runner measures it (process RSS) only on Linux.

### JAR sizes (each with all of its dependencies)

| JAR | Size (MB) | What is inside |
|---|---|---|
| `engine-tess4j.jar` | 28.7 | Tess4J and its dependencies (including PDFBox), native libraries for Windows only |
| `engine-bytedeco.jar` | 15.7 | Native libraries for both Windows x64 and Linux x64 |
| `engine-javaocr.jar` | 0.1 | Pure Java |
| `ocr-comparison.jar` | 44.5 | The runner with all three engines |

The bytedeco JAR is smaller even though it carries native libraries for two platforms. On Linux, the Tess4J JAR is the same size, and Tesseract must also be installed on the machine.

### Shared run versus separate runs

- In a shared run, all engines run one after another in the same JVM. The engine that runs first pays for warming up the JVM (loading shared classes, the JIT compiler). The engines after it get native libraries that are already loaded, and memory accumulates. So a shared run is biased against the engine that runs first, and its memory figures cannot be attributed to one engine. For this reason, the comparison is based on the separate runs (`--engines <name>`).
- In this run the effect on times was small: on lines 1, 6, 7 and 8, Tess4J took 1,372 ms in the shared run (where it ran first) against 1,432 ms alone, and bytedeco took 603 ms against 716 ms. The difference is within the variation between runs. The effect on memory is structural.
- In an earlier 2-image test run (output not kept), bytedeco's `init()` took 2,799 ms instead of about 270 ms. The likely reason is that on its first run on a machine, JavaCPP extracts its native libraries from the JAR to a cache folder (`~/.javacpp/cache`). A new worker instance would pay this once. On Linux the first-run cost was much smaller, about 100 ms (see "Results: Linux").

## Results: Linux

Environment, 2026-11-13:

- EC2 `t3.small` (2 vCPU, 2 GB), credit specification `standard`.
- Ubuntu 26.04.1 LTS, x86_64. OpenJDK 17.0.21. Max heap: 478 MB (the JVM default, a quarter of the memory).
- Tesseract 5.5.0 and Leptonica 1.86.0 from the Ubuntu repository. Only Tess4J needs them; bytedeco uses its own Tesseract 5.5.3 and Leptonica 1.87.0 from its JAR.
- tessdata: `/usr/share/tesseract-ocr/5/tessdata`, from the package `tesseract-ocr-eng`. Both engines used the same file. It is not the same file as on Windows (`tesseract-ocr/tessdata`).

Raw results, in `spikes/ocr-comparison/results/`, run in this order, each engine alone, all 24 lines:

1. `linux-bytedeco.md`: bytedeco, the first run on the instance.
2. `linux-tess4j.md`: Tess4J.
3. `linux-bytedeco-2.md`: bytedeco again, after Tess4J.

The downloads were the same as on Windows: the same 12 lines succeeded, and the failures were the same (`HTTP 404` and `ConnectException`).

### Speed per image

| Image (lines) | Tess4J (ms) | bytedeco, run 1 (ms) | bytedeco, run 2 (ms) |
|---|---|---|---|
| 1 | 966 | 103 | 104 |
| 6, 13, 20 | 652, 658, 591 | 177, 178, 177 | 177, 177, 177 |
| 7, 14, 21 | 2,254, 2,164, 2,168 | 427, 426, 424 | 427, 424, 424 |
| 8, 15, 22 | 515, 447, 426 | 65, 66, 66 | 65, 66, 66 |
| 16, 23 | 2,150, 2,152 | 358, 355 | 358, 355 |
| Init (once) | 16 | 329 | 224 |
| Total for 12 images | 15,143 | 2,822 | 2,820 |
| Average per image | 1,262 | 235 | 235 |

- bytedeco: about 235 ms per image, very stable between the two runs.
- Tess4J: about 1,260 ms per image, 5.4 times slower than bytedeco (on Windows: about 2 times).
- bytedeco's `init()`: 329 ms in the first run on the instance, 224 ms in the second. The difference of about 100 ms is attributed to extracting the native libraries to the cache folder, which happens only on the first run. It was not measured separately.
- Tess4J works on Linux with Tesseract 5.5.0 from the Ubuntu repository.

### Checking a confounding factor: CPU credits

`t3` instances can be slowed down when they run out of CPU credits. bytedeco was run again after Tess4J, and got the same total time (2,820 ms against 2,822 ms). So a CPU slowdown caused by credits did not explain the gap.

### Why the gap is larger on Linux

Not measured. Hypotheses:

- Tess4J creates the native engine on every call. On a machine with 2 vCPU this fixed cost may be larger than on the 24-CPU Windows machine.
- Differences in how the Ubuntu repository builds Tesseract, compared with the build inside bytedeco.

One observation that bears on them: the gap grows with the image, from about 400 ms on the small image of line 8 to about 1,800 ms on lines 7 and 16. So a fixed cost per call alone does not explain it.

### Quality

- Unlike Windows, the texts of the two engines were not identical on Linux. On each of the 5 distinct images, the text length differs by 1 to 13 characters, and the first 100 characters differ. For example, on line 6, Tess4J returned `ABCDEFGHIJKLMNOPQRSTUVUWXYZ` and bytedeco returned `ABCDEFGHIJKLMNOPQRS TUVWXYZ`. On line 1, bytedeco returned `nopqrstuvwxyz` and Tess4J returned `nopqrstuvwxyzZ`.
- The likely reason is that on Linux the two engines are no longer the same engine: Tess4J used Tesseract 5.5.0 and Leptonica 1.86.0 from Ubuntu, and bytedeco used 5.5.3 and 1.87.0. Neither engine is consistently better.
- The results of bytedeco itself differ between Windows and Linux (the same Tesseract 5.5.3, but a different `eng.traineddata`). So the choice of the language data file affects the text, and should be made on purpose.

### Memory

| Engine | Process RSS | Heap used after the run (MB) | Heap committed (MB) |
|---|---|---|---|
| Tess4J | 168,184 kB (about 164 MB) | 8 | 37 |
| bytedeco, run 1 | 125,848 kB (about 123 MB) | 7 | 32 |
| bytedeco, run 2 | 126,508 kB (about 124 MB) | 7 | 32 |

- RSS is the whole memory of the process, including the native memory of Tesseract. bytedeco used about 41 MB less than Tess4J.
- Both fit comfortably in a 2 GB instance with one engine. This was measured with one thread; several engines in parallel were not measured.

### JAR sizes

Only `ocr-comparison.jar` (44.5 MB) was copied to the instance, so the sizes per engine are those measured on Windows (the same JARs).

### Limits

- The sample is 5 distinct images (12 successful lines, with repeats), all of them font sample images.
- One run of Tess4J and two runs of bytedeco on one instance.

## Conclusion

bytedeco was chosen: Tesseract 5.5.3 through bytedeco javacpp-presets, with native libraries for `windows-x86_64` and `linux-x86_64` only. The decision and its reasons are in `docs/decisions/0010-ocr-library.md`.
