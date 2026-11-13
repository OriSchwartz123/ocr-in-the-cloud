# worker Specification

## Purpose
Defines how a worker processes one image task: downloading the image from its link, recognizing its text with OCR, and classifying every failure as a permanent error or a transient error, so that each image ends in exactly one outcome.

## Requirements

### Requirement: Processing an image ends in exactly one outcome

Processing the image at a link SHALL end in exactly one of three outcomes, and SHALL NOT throw: a success with the extracted text; a permanent error with a short error description; or a transient error. Only a permanent error carries an error description, because only a permanent error becomes an error result (0007).

#### Scenario: A readable image
- **WHEN** the link points to a PNG image that contains the text `HELLO`
- **THEN** the outcome is a success, and its text contains `HELLO`

### Requirement: Permanent errors

Each of these SHALL end in a permanent error with the given description (0013): a link that is not a valid `http` or `https` URI with a host (`invalid link`), found without any connection; a host that does not exist (`host not found`); a status other than 200 that is not a transient error (`HTTP <status>`); an image above 10 MB or 25 million pixels (`image too large`...); a body that is empty or not an image (`not an image`); no OCR result (`OCR failed`).

#### Scenario: Another scheme
- **WHEN** the link is `ftp://example.com/a.png`
- **THEN** the outcome is a permanent error with the description `invalid link`, and no connection is made

#### Scenario: Not a URI
- **WHEN** the link is `http://exa mple.com/a.png`
- **THEN** the outcome is a permanent error with the description `invalid link`

#### Scenario: Unknown host
- **WHEN** the link is `http://host-that-does-not-exist.invalid/a.png`
- **THEN** the outcome is a permanent error with the description `host not found`

#### Scenario: Not found
- **WHEN** the server answers with status 404
- **THEN** the outcome is a permanent error with the description `HTTP 404`

#### Scenario: No permission
- **WHEN** the server answers with status 403
- **THEN** the outcome is a permanent error with the description `HTTP 403`

#### Scenario: Content-Length above the limit
- **WHEN** the server answers with status 200 and `Content-Length` of 20 MB
- **THEN** the outcome is a permanent error whose description starts with `image too large`, and the body is not read

#### Scenario: No Content-Length, and a body above the limit
- **WHEN** the server answers with status 200, without `Content-Length`, and sends more than 10 MB
- **THEN** the outcome is a permanent error whose description starts with `image too large`, and no more than 10 MB of the body is read

#### Scenario: A small file with many pixels
- **WHEN** the link points to a PNG file of less than 1 MB with 6,000 × 5,000 pixels
- **THEN** the outcome is a permanent error whose description starts with `image too large`, and the image is not decoded or passed to OCR

#### Scenario: An HTML page with status 200
- **WHEN** the server answers with status 200 and an HTML page
- **THEN** the outcome is a permanent error with the description `not an image`

#### Scenario: An empty body
- **WHEN** the server answers with status 200 and an empty body
- **THEN** the outcome is a permanent error with the description `not an image`

#### Scenario: The engine returns no result
- **WHEN** the OCR engine returns no text, as opposed to an empty text, for an image that was read
- **THEN** the outcome is a permanent error with the description `OCR failed`

### Requirement: Transient errors

Each of these SHALL end in a transient error (0013): a connection that is refused or cannot be made for a reason other than an unknown host; a connection lost while the response is read; connecting for more than 15 seconds, or a whole request of more than 30 seconds; status 408, 429 or 5xx; an out-of-memory error during the download or the OCR, after which the next image SHALL be processed normally; and any exception that is on neither list (0007).

#### Scenario: Connection refused
- **WHEN** the link points to a port on the local computer where nothing listens
- **THEN** the outcome is a transient error

#### Scenario: Connection closed in the middle of the body
- **WHEN** the server sends status 200 and part of the body, then closes the connection
- **THEN** the outcome is a transient error

#### Scenario: A server that does not answer in time
- **WHEN** the server accepts the connection and sends no response for more than 30 seconds
- **THEN** the outcome is a transient error, at most a few seconds after 30 seconds from the start of the request

#### Scenario: Server error
- **WHEN** the server answers with status 503
- **THEN** the outcome is a transient error

#### Scenario: Too many requests
- **WHEN** the server answers with status 429
- **THEN** the outcome is a transient error

#### Scenario: Out of memory during OCR
- **WHEN** an out-of-memory error is thrown while an image is processed
- **THEN** the outcome is a transient error, and the next image is processed normally

#### Scenario: An exception that is on neither list
- **WHEN** processing fails with an exception that is not on the list of permanent errors or on the list of transient errors
- **THEN** the outcome is a transient error (0007)

### Requirement: Redirects are followed, except from https to http

The download SHALL follow redirects, except a redirect from `https` to `http`. The status after the redirects is the one that is classified: only status 200 SHALL continue to the size checks and the OCR, and a redirect that is not followed SHALL be classified by its own status.

#### Scenario: Redirect to the image
- **WHEN** the server answers with status 301 and a `Location` of an image on the same server
- **THEN** the image is downloaded, and the outcome is the outcome for that image

### Requirement: An image without text is a success

When OCR runs on an image and finds no text, the outcome SHALL be a success with an empty text, because the assignment says a worker identifies the text in an image "if any" (assignment p. 1; 0013).

#### Scenario: A blank image
- **WHEN** the link points to a white PNG image with no text
- **THEN** the outcome is a success, and its text is empty or contains only whitespace

### Requirement: The error description is short

The error description of a permanent error SHALL be one line of at most 200 characters, with no stack trace, because it is the "short exception description" of the output line (assignment p. 3).

#### Scenario: Description of a missing image
- **WHEN** the server answers with status 404
- **THEN** the error description is exactly `HTTP 404`

### Requirement: No downloaded file is left behind

After processing an image, whatever its outcome, the downloaded file SHALL no longer exist on the local disk.

#### Scenario: After a successful image and after a failed one
- **WHEN** one image is processed with a success, and another with the error `not an image`
- **THEN** no file that the processing created remains in the temporary folder

### Requirement: OCR engines are independent

Each OCR engine SHALL be initialized once and reused for every image it processes. Several engines SHALL be able to exist in one process at the same time, with no state shared between them, so that a later change can give each thread its own engine. One engine SHALL NOT be used by more than one thread at a time.

#### Scenario: Two images in a row
- **WHEN** one engine processes two images one after the other
- **THEN** the language data is loaded once, not once per image

#### Scenario: Two engines in one process
- **WHEN** two engines are created in the same process, each processes an image, and then the first is closed
- **THEN** both images are recognized, and the second engine still recognizes an image after the first was closed

### Requirement: The worker requires the folder of the language data

The worker SHALL require the argument `ocr.tessdata=<folder>` (0014). At startup, before any other work, it SHALL check that the folder contains `eng.traineddata` and initialize the OCR engine. If the argument is missing, the file is not there, or the initialization fails, the worker SHALL print an error and exit with a non-zero status.

#### Scenario: The argument is missing
- **WHEN** the worker starts with the six settings arguments and without `ocr.tessdata`
- **THEN** it exits with a non-zero status and an error that names `ocr.tessdata`

#### Scenario: The folder has no language data
- **WHEN** the worker starts with `ocr.tessdata` pointing to an empty folder
- **THEN** it exits with a non-zero status and an error that names `eng.traineddata` and the folder

#### Scenario: A valid folder
- **WHEN** the worker starts with valid settings and `ocr.tessdata` pointing to a folder that contains `eng.traineddata`
- **THEN** it initializes the OCR engine and exits with status 0
