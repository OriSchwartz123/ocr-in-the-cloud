# `barcodesoft.com`: `Stream N cancelled` (task 9.1 of `ec2-deployment`, P5)

Date: 2026-11-15. Run from the student's computer (Windows 11), read-only GETs of the two links of `barcodesoft.com` in `samples/input-example.txt`: `http://www.barcodesoft.com/barcode-image/ocrbrep.png` (lines 5, 12 and 19) and `http://www.barcodesoft.com/barcode-image/ocramapping.jpg` (line 24). The question is in `docs/open-questions.md` (Worker). **No decision is made here: the student decides.**

## The question

On every run (local and on EC2) the worker ends these links as `failed after 3 attempts`, after three receives that each ended as `TransientError[ExecutionException: java.io.IOException: Stream N cancelled]`. The open question says: "Stream N cancelled" is a stream of an HTTP/2 connection, "so the worker's HTTP client talked HTTP/2 to the server, and the server cancelled the stream". This experiment checks that.

## 1. `curl`: HTTP/2 could not be tested with it

- Both `curl` builds on this computer lack HTTP/2: `curl 8.16.0` (Git for Windows) answers `option --http2: the installed libcurl version does not support this`, and `C:\Windows\System32\curl.exe 8.22.0` has no `HTTP2` in its features. So there is **no run of `curl` over HTTP/2** in this record. Nothing was installed. A real `curl --http2` needs another build, for example the Docker image `curlimages/curl` (Docker is installed here), which pulls an image from the internet: not done without the student's approval.
- `curl --http1.1 -L -sS --max-time 40 -o /dev/null -w "http_version=%{http_version} code=%{http_code} size=%{size_download} redirects=%{num_redirects} url_effective=%{url_effective} time=%{time_total}s\n" <link>`, three runs for each link; and the same with `-v` to read the headers of each hop:
  - `http://www.barcodesoft.com/barcode-image/ocrbrep.png`: `301 Moved Permanently`, `Location: https://www.barcodesoft.com/barcode-image/ocrbrep.png`, `Server: cloudflare`, then on the https address `404 Not Found`, `Content-Type: text/plain`, 527 bytes. 0.54 to 0.90 s.
  - `.../ocramapping.jpg`: the same, 0.64 to 0.75 s.
  - So **the images do not exist any more: the server answers `404` over HTTP/1.1**. The response has `alt-svc: h3=":443"` (the site also offers HTTP/3); with `curl --http1.1` the https hop negotiated `http/1.1` by ALPN.

## 2. The JDK's `HttpClient` (the worker's own client), a plain GET

`spikes/barcodesoft/Barcodesoft.java`, redirects `NORMAL` as in the worker, a body handler that reads the whole body, three runs for each combination:

| link | requested | result |
|---|---|---|
| `ocrbrep.png` | HTTP/2 | `404`, protocol `HTTP_2`, 527 bytes, final URI `https://www.barcodesoft.com/...`, 0.53 to 0.68 s (3 of 3) |
| `ocrbrep.png` | HTTP/1.1 | `404`, protocol `HTTP_1_1`, 527 bytes, 0.55 to 0.62 s (3 of 3) |
| `ocramapping.jpg` | HTTP/2 | `404`, protocol `HTTP_2`, 527 bytes, 0.53 to 0.54 s (3 of 3) |
| `ocramapping.jpg` | HTTP/1.1 | `404`, protocol `HTTP_1_1`, 527 bytes, 0.56 to 0.59 s (3 of 3) |

So over HTTP/2 too, the server answers a clean `404`: **the server does not cancel the stream**. The redirect goes to `https`, where the server speaks HTTP/2 (the Java client switched to `HTTP_2` after the redirect, as it asked).

## 3. The worker's pattern, alone

The worker's `ImageDownloader.FileSubscriber.onSubscribe` does, for a status other than 200, `subscription.cancel()` and then completes its own result with the `ImageError` (the classified status). `spikes/barcodesoft/CancelRace.java` is only that: a body subscriber that cancels in `onSubscribe` and completes with a marker exception; what does the future of `sendAsync` give? 10 runs for each combination:

| link | requested | the marker (the status reaches the worker) | something else |
|---|---|---|---|
| `ocrbrep.png` | HTTP/2 | 0 | **10**: `IOException: Stream 1 cancelled` |
| `ocrbrep.png` | HTTP/1.1 | 10 | 0 |
| `ocramapping.jpg` | HTTP/2 | 0 | **10**: `IOException: Stream 1 cancelled` |
| `ocramapping.jpg` | HTTP/1.1 | 10 | 0 |
| `idautomation.com/.../new_sizes_ocr.png` (a `404` on a server with no HTTP/2, a control) | HTTP/2 | 10 | 0 |
| the same control | HTTP/1.1 | 10 | 0 |

## What this shows

- **The message `Stream N cancelled` is the worker's own cancel, not the server's.** The stream is cancelled by `subscription.cancel()` in `onSubscribe`. Over HTTP/2 the cancel is a `RST_STREAM`, and the client's own exception (`IOException: Stream 1 cancelled`) reaches the future instead of the worker's `ImageError`. Over HTTP/1.1 the cancel closes the connection and the worker's error wins. `toImageError` finds no `ImageError` in the chain and classifies the `IOException` as transient (0013), so a `404` becomes three receives and `failed after 3 attempts`.
- It happens only when the server speaks HTTP/2 and the answer is not 200. Here that is these two links: `barcodesoft.com` redirects to `https`, where Cloudflare offers HTTP/2. The other dead links of the sample are on servers with no HTTP/2 (control above) and give their `HTTP 404` or `host not found`.
- The same pattern, in the same method, is also used when `Content-Length` is above the limit (`tooLarge` in `apply`), and in `onNext` when the body passes the limit. Not tested here: a server with HTTP/2 and a large file would, by the same reasoning, give a transient `Stream N cancelled` instead of `image too large`. The test server of the worker is HTTP/1.1 only, so no test of the worker shows it.
- The statement in `docs/open-questions.md` that "the server cancelled the stream" is not what this experiment found.

## The options (for the student to decide; nothing is changed)

The open question lists (a) leave it, (c) HTTP/1.1 only, (d) a permanent error; (b) is this check. After it, in order of what each changes:

- (a) Leave it: the output line says `failed after 3 attempts` instead of `HTTP 404`, and each such link costs 3 receives. The error is in the output, as 0007 and 0013 say, but the description is not the real reason.
- (c) The worker's `HttpClient` set to HTTP/1.1: the `404` reaches the worker as `HTTP 404` (3 of 3, in section 3). Cost: no HTTP/2 for any server (the downloader fetches one image from each link, so HTTP/2 gives little), and the cancel race stays in the code for any other case of HTTP/2.
- (d) Classifying `Stream N cancelled` as permanent: hides every real transient case of this error, and a `404` still reads `... cancelled` instead of `HTTP 404`. This experiment gives no support to it.
- (e) New: fix the handler itself, so the status of a rejected response is not lost: for a status other than 200, and for a `Content-Length` above the limit, do not cancel but discard the body (a `404` body is a few hundred bytes), and complete with the rejection when the response ends; a body that passes the limit while it is read still has to be cancelled, so it needs its own handling. Cost: a change to `ImageDownloader`, with a test that needs an HTTP/2 server (the test server is HTTP/1.1 only), which is more work than (c). It would give `HTTP 404`, `image too large` and keeps HTTP/2.

A change to the worker, if any, is a new task with its test written first (task 9.1).

## Files

- `spikes/barcodesoft/Barcodesoft.java`: `java Barcodesoft.java`.
- `spikes/barcodesoft/CancelRace.java`: `java CancelRace.java <link>`.

## The decision and the fix (2026-11-15)

The student chose option (e): fix the handler so that the status is not lost, and check also the `Content-Length` above the limit, which uses the same cancel. Recorded in 0013 ("A rejected response on an HTTP/2 stream"), task 9.2 of `ec2-deployment`, and removed from `docs/open-questions.md`.

- **Tests first.** `ImageDownloaderHttp2Test` against `Http2TestServer`, a local server that speaks HTTP/2 over cleartext (h2c by the `Upgrade` of HTTP/1.1, as the JDK's client offers), built on the Netty classes that the AWS SDK already brings (no new dependency). Three paths, each 10 times, and a download of a good image to show the server speaks HTTP/2 (the server counts the HTTP/2 streams). On the code before the fix, **30 of 30** runs failed with `TransientError[ExecutionException: IOException: Stream 1 cancelled]`: a `404`, a `Content-Length` of 11 MB and a body of 12 MB with no length. So the second path of the student's question, the `Content-Length` above 10 MB, had the same defect, and so did the third (a body that passes the limit while it is read).
- **The fix, in `ImageDownloader`.** A first try, to complete the result before the cancel, cut the failures but did not remove them (1 to 3 in 30 runs): the race is inside the client. The fix that holds: the subscriber records its own rejection before it cancels, and `download` reports that rejection, whichever exception the client's future carries. The cancel stays (an 11 MB body must not be read to be refused), and it no longer decides the answer. Not what the student's wording, "close the body without a cancel that throws", described literally: the cancel still happens, and what changed is that its exception no longer reaches the caller as the answer.
- **After the fix:** 15 runs of the two downloader test classes without a failure, 4 runs of all the tests of the worker (144 tests), `mvnw.cmd install` passes.
- **The real links.** `spikes/barcodesoft/DownloaderCheck.java` runs the real `ImageProcessor` from `dist/worker.jar` 10 times against each link: `ocrbrep.png`, `ocramapping.jpg` and, as a control, `idautomation.com/.../new_sizes_ocr.png`. All 30 runs gave `PermanentError[description=HTTP 404]`; `barcodesoft.com` is the case that went over HTTP/2 (after the redirect to `https`). The downloader cannot be forced to HTTP/1.1, so the HTTP/1.1 side is `curl --http1.1` above (404 on 3 of 3).
- **`CancelRace` stays as the baseline.** It models the code before the fix (cancel, then complete), so it still shows `Stream 1 cancelled` over HTTP/2 (10 of 10) and the status over HTTP/1.1 (10 of 10); it is not a test of the fix.
