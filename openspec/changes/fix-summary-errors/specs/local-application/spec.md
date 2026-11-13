# Spec Delta

## MODIFIED Requirements

### Requirement: An unusable summary file stops the client

When the summary file cannot be read, the local application SHALL stop with an error that names the line of the file and the reason, and SHALL NOT write the output file (0018). This covers a summary file that does not exist, a line that is invalid (see `storage-layout`), a line that is the JSON value `null`, a link or an error description that cannot be written as UTF-8 (an unpaired surrogate), and line numbers that repeat or decrease. It is found before any output is written.

#### Scenario: An invalid line
- **WHEN** line 2 of a summary file of three lines is not valid JSON
- **THEN** the error names line 2 of the summary file, and no output file and no temporary file exist afterwards

#### Scenario: A line that is the JSON value null
- **WHEN** line 2 of a summary file of three lines is `null`
- **THEN** the error names line 2 of the summary file, and no output file and no temporary file exist afterwards

#### Scenario: A link that cannot be written as UTF-8
- **WHEN** the link on line 2 contains an unpaired surrogate, such as the JSON escape `\ud800`
- **THEN** the error names line 2 and says that the link cannot be written as UTF-8, and no output file and no temporary file exist afterwards

#### Scenario: An error description that cannot be written as UTF-8
- **WHEN** the error description on line 2 contains an unpaired surrogate
- **THEN** the error names line 2 and says that the error description cannot be written as UTF-8, and no output file and no temporary file exist afterwards

#### Scenario: A character outside the basic plane is not an error
- **WHEN** a link or an error description contains a character written as a valid surrogate pair, such as `😀`
- **THEN** the line is accepted

#### Scenario: Line numbers out of order
- **WHEN** the summary file has the line numbers 1, 3 and 2, in this order
- **THEN** the error names both line numbers, and no output file is written

#### Scenario: An empty line at the end
- **WHEN** the summary file ends with a line break after its last line
- **THEN** it is read as usual, and the empty line after the line break is not an error

### Requirement: The HTML is written to the output file

The local application SHALL write the HTML to a temporary file in the folder of `outputFileName`, and only when the whole HTML has been written, rename it to `outputFileName`, replacing an existing file (0019). When writing fails, the error reported SHALL be the one that caused the failure, even if deleting the temporary file fails as well.

#### Scenario: Writing the output
- **WHEN** the HTML of a summary file has been built, and `outputFileName` is `out.html` in a folder that exists
- **THEN** `out.html` contains that HTML, and no temporary file is left in the folder

#### Scenario: The output file already exists
- **WHEN** `out.html` already exists with other content
- **THEN** it is replaced by the new HTML

#### Scenario: A failure in the middle
- **WHEN** building the HTML fails after some entries have been written
- **THEN** `outputFileName` is not created, an existing `outputFileName` is left unchanged, and the temporary file is deleted

#### Scenario: The temporary file cannot be deleted
- **WHEN** building the HTML fails, and deleting the temporary file fails too
- **THEN** the error reported is the one that caused the building to fail, and the failure to delete is attached to it and not lost
