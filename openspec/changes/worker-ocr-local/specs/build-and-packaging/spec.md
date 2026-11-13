# Spec Delta

## ADDED Requirements

### Requirement: OCR dependencies only in the worker

The OCR library, Tesseract 5.5.3 through bytedeco 1.5.14 (0010), SHALL be a dependency of `worker` only (0009). `worker.jar` SHALL contain the native libraries of Tesseract and Leptonica for `windows-x86_64` and `linux-x86_64`, and for no other platform. The versions SHALL be set in one place for the whole project.

#### Scenario: Dependency tree of the other modules
- **WHEN** the dependency trees of `common`, `local-app` and `manager` are listed
- **THEN** none of them contains an artifact of the group `org.bytedeco`

#### Scenario: Platforms inside the worker JAR
- **WHEN** the contents of `worker.jar` are listed
- **THEN** it contains native libraries under `windows-x86_64` and `linux-x86_64`, and under no other platform

#### Scenario: The worker JAR runs OCR without installing anything
- **WHEN** `worker.jar` is run with valid settings and `ocr.tessdata` pointing to a folder with `eng.traineddata`, on a computer where Tesseract is not installed
- **THEN** it initializes the OCR engine and exits with status 0

### Requirement: The build does not need the language data or the internet in tests

The tests SHALL NOT access the internet. The tests that need `eng.traineddata` SHALL look for it in `tessdata/` at the repository root, then in the folder in the environment variable `TESSDATA_PREFIX`, and SHALL be skipped with a message that names both places if neither has it (0014). `eng.traineddata` SHALL stay git-ignored.

#### Scenario: Clean clone without the language data
- **WHEN** `mvnw.cmd verify` is run on a computer with no `tessdata/` folder and no `TESSDATA_PREFIX`
- **THEN** the build succeeds, the OCR tests are reported as skipped with a message, and the download and classification tests run and pass

#### Scenario: The language data at the repository root
- **WHEN** `mvnw.cmd verify` is run with `eng.traineddata` in `tessdata/` at the repository root
- **THEN** the OCR tests run and pass

#### Scenario: Status after a build with the language data
- **WHEN** the project is built with `eng.traineddata` in `tessdata/` and `git status` is run
- **THEN** neither the folder nor the file appears as a new file
