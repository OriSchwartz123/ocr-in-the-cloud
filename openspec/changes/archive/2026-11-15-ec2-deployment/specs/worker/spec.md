## ADDED Requirements

### Requirement: One log line per image

The worker SHALL log one info line for every image it processes, whatever the outcome, with the task ID, the line number, the outcome (success, permanent error or transient error), and the time in milliseconds of the download and of the OCR (0024).

#### Scenario: A successful image
- **WHEN** a worker processes the image task of line 3 of a task, and its OCR succeeds
- **THEN** its log has one info line with the task ID, line 3, the outcome success, and the two times

#### Scenario: A permanent error
- **WHEN** a worker processes an image task whose link gives `HTTP 404`
- **THEN** its log has one info line for that image, with the outcome permanent error and the time of the download

### Requirement: A rejected response keeps its own error on an HTTP/2 stream

When the worker's downloader rejects a response (a status other than 200, a `Content-Length` above the limit, or a body that passes the limit), it SHALL report its own rejection (`HTTP <status>`, `image too large: more than 10 MB`), and not an error of the connection that its cancel of the body causes, whether the response came over HTTP/1.1 or over HTTP/2 (0013).

#### Scenario: A 404 over HTTP/2
- **WHEN** a link redirects to a server that speaks HTTP/2 and answers `404`
- **THEN** the image ends with the permanent error `HTTP 404`, and not with a transient `Stream N cancelled`

#### Scenario: A content length above the limit over HTTP/2
- **WHEN** a server that speaks HTTP/2 answers `200` with a `Content-Length` of 11 MB
- **THEN** the image ends with the permanent error `image too large: more than 10 MB`
