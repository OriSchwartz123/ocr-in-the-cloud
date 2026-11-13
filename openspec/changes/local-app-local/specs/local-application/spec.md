# Spec Delta

## ADDED Requirements

### Requirement: The HTML document

The HTML output SHALL start with `<!DOCTYPE html>`, have a head that declares `<meta charset="utf-8">` and the title `OCR`, and a body with one `<p>` per line of the summary file, each one closed. The file SHALL be written in UTF-8 (0018).

#### Scenario: The head and the body
- **WHEN** the HTML is built from a summary file of two lines
- **THEN** it starts with `<!DOCTYPE html>`, its head has `<meta charset="utf-8">` and `<title>OCR</title>`, and its body has exactly two `<p>` elements, each closed with `</p>`

#### Scenario: A character outside windows-1252
- **WHEN** an extracted text contains `שלום` or `€`
- **THEN** the output file shows those characters unchanged when opened in a browser

### Requirement: One HTML entry per summary line, in order

The HTML output SHALL contain exactly one entry per line of the summary file, in the order of the summary file, which is line-number order (0006). Two lines with the same link SHALL give two entries (0005).

#### Scenario: Three lines
- **WHEN** the HTML is built from a summary file with the line numbers 1, 2 and 3
- **THEN** it has three entries, for line 1, line 2 and line 3, in this order

#### Scenario: The same link twice
- **WHEN** the summary file has the same link on line 1 and on line 2, each with its own text
- **THEN** the HTML has two entries for that link, each with the text of its own line

### Requirement: The entry of a successful image

The entry of a successful line SHALL be `<p><img src="LINK"><br>TEXT</p>`, with the link from the summary line and the text read from the S3 location in it (0006, 0017). The line breaks at the end of the text SHALL be removed (0018), and each other line break (`\n`, `\r\n` or `\r`) SHALL become `<br>` (0018). Spaces and tabs SHALL be kept.

#### Scenario: A one-line text
- **WHEN** the HTML is built from a successful summary line with the link `http://example.com/a.png` whose text, at its location, is `3D Text`
- **THEN** its entry is `<p><img src="http://example.com/a.png"><br>3D Text</p>`

#### Scenario: A text of two lines
- **WHEN** the text at the location of a successful line is `first` and `second`, separated by `\n` or by `\r\n`
- **THEN** its entry shows `first<br>second` after the image, with one `<br>` between them

#### Scenario: Line breaks at the end of the text
- **WHEN** the text at the location of a successful line is `3D Text` followed by `\n`, or by `\r\n\r\n`
- **THEN** its entry is `<p><img src="LINK"><br>3D Text</p>`, with no `<br>` after the text

#### Scenario: Spaces at the end are kept
- **WHEN** the text is `3D Text ` with a space before a final `\n`
- **THEN** the line break is removed and the space is kept

#### Scenario: A text of line breaks only
- **WHEN** the text is `\n\n`
- **THEN** the entry is that of an empty text

#### Scenario: An empty text
- **WHEN** the text at the location of a successful line is empty
- **THEN** the entry has the image and no text, and it is not shown as an error (0013)

### Requirement: The entry of an image that failed

The entry of a failed line SHALL be `<p>LINK DESCRIPTION</p>`: the link from the summary line, one space, and its error description, with no image (0006, 0018).

#### Scenario: A link that was not found
- **WHEN** the HTML is built from a failed summary line with the link `http://example.com/missing.png` and the error description `HTTP 404`
- **THEN** its entry is `<p>http://example.com/missing.png HTTP 404</p>`, and it has no `<img>`

### Requirement: A missing text is an error entry

When there is no text at the S3 location of a successful line, that line SHALL be shown as the entry of an image that failed, with its link and the description `text missing`, and the entries of the other lines SHALL be written as usual (0018).

#### Scenario: The text of line 2 is missing
- **WHEN** the summary file has three successful lines, and there is no text at the location of line 2
- **THEN** the output has three entries: line 1 and line 3 with their texts, and line 2 as `<p>LINK text missing</p>` with the link of line 2

### Requirement: A text that cannot be read is an error entry

When a text exists at the S3 location of a successful line but cannot be read, that line SHALL be shown as the entry of an image that failed, with its link and the description `text unreadable`, and the other entries SHALL be written as usual (0018). A text SHALL be decoded as UTF-8 so that invalid bytes are reported as an error; they SHALL NOT be replaced.

#### Scenario: Invalid UTF-8
- **WHEN** the text of line 2 contains the byte `0xFF`, which is not valid UTF-8
- **THEN** line 2 is `<p>LINK text unreadable</p>`, the output contains no `�`, and lines 1 and 3 are written

#### Scenario: Missing and unreadable are told apart
- **WHEN** the text of line 1 is missing and the text of line 2 is not valid UTF-8
- **THEN** line 1 has the description `text missing` and line 2 has `text unreadable`

### Requirement: An unusable summary file stops the client

When the summary file cannot be read, the local application SHALL stop with an error that names the line of the file and the reason, and SHALL NOT write the output file (0018). This covers a summary file that does not exist, a line that is invalid (see `storage-layout`), and line numbers that repeat or decrease.

#### Scenario: An invalid line
- **WHEN** line 2 of a summary file of three lines is not valid JSON
- **THEN** the error names line 2 of the summary file, and no output file and no temporary file exist afterwards

#### Scenario: Line numbers out of order
- **WHEN** the summary file has the line numbers 1, 3 and 2, in this order
- **THEN** the error names both line numbers, and no output file is written

#### Scenario: An empty line at the end
- **WHEN** the summary file ends with a line break after its last line
- **THEN** it is read as usual, and the empty line after the line break is not an error

### Requirement: Every text in the HTML is escaped

Every text inserted into the HTML SHALL be escaped first: the extracted text, the link and the error description, both inside an element and inside an attribute value. No inserted text SHALL be able to add an element or an attribute, or end one early (0006).

#### Scenario: OCR text with HTML characters
- **WHEN** an extracted text is `<b>a & "b"</b>`
- **THEN** the browser shows exactly `<b>a & "b"</b>` as text, and the HTML contains no `<b>` element

#### Scenario: A link with a quote
- **WHEN** a link contains `"` or `>`, such as `http://example.com/a.png?x="><script>`
- **THEN** the image source is that whole link, and the HTML contains no `<script>` element

#### Scenario: An error description with HTML characters
- **WHEN** an error description contains `<` or `&`
- **THEN** the browser shows them as text

### Requirement: The HTML is written to the output file

The local application SHALL write the HTML to a temporary file in the folder of `outputFileName`, and only when the whole HTML has been written, rename it to `outputFileName`, replacing an existing file (0019).

#### Scenario: Writing the output
- **WHEN** the HTML of a summary file has been built, and `outputFileName` is `out.html` in a folder that exists
- **THEN** `out.html` contains that HTML, and no temporary file is left in the folder

#### Scenario: The output file already exists
- **WHEN** `out.html` already exists with other content
- **THEN** it is replaced by the new HTML

#### Scenario: A failure in the middle
- **WHEN** building the HTML fails after some entries have been written
- **THEN** `outputFileName` is not created, an existing `outputFileName` is left unchanged, and the temporary file is deleted

### Requirement: The folder of the output file must exist

The folder of `outputFileName` SHALL be an existing folder, checked at startup with the other arguments and before any call to AWS, and again when the file is written. The local application SHALL NOT create it (0019). A name with no folder refers to the working directory.

#### Scenario: The folder does not exist
- **WHEN** the local application starts with `input.txt missing-folder/out.html 2 5`, and `missing-folder` does not exist
- **THEN** it exits with a non-zero status and an error that names `missing-folder`, before the settings are loaded

#### Scenario: A name with no folder
- **WHEN** the local application starts with `input.txt out.html 2 5`
- **THEN** the folder of the output file is the working directory, and the arguments are accepted

### Requirement: The output file name must not be empty

An empty `outputFileName` SHALL be rejected at startup, with an error that names outputFileName (0019).

#### Scenario: An empty output name
- **WHEN** the local application starts with `input.txt "" 2 5`
- **THEN** it exits with a non-zero status and an error that names outputFileName

### Requirement: The output file must not be the input file

An `outputFileName` that is the same file as `inputFileName` on the file system SHALL be rejected at startup, with an error that names both (0019).

#### Scenario: The same file by another name
- **WHEN** the local application starts with `input.txt ./input.txt 2 5`
- **THEN** it exits with a non-zero status and an error that names both arguments, and `input.txt` is unchanged

### Requirement: The output file must not be a folder

An `outputFileName` that is an existing folder SHALL be rejected at startup, with an error that names it, before the settings are loaded and before any call to AWS (0019).

#### Scenario: An existing folder as the output
- **WHEN** the local application starts with `input.txt samples 2 5`, and `samples` is an existing folder
- **THEN** it exits with a non-zero status and an error that names `samples`, and the folder is unchanged

## MODIFIED Requirements

### Requirement: The input file must exist

The input file SHALL be an existing, readable regular file. The checks of the output file are in the requirements "The folder of the output file must exist", "The output file name must not be empty", "The output file must not be the input file" and "The output file must not be a folder".

#### Scenario: Input file does not exist
- **WHEN** the local application starts with `missing.txt out.html 2 5` and `missing.txt` does not exist
- **THEN** it exits with a non-zero status and an error that names `missing.txt`
