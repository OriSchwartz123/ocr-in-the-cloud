# build-and-packaging Specification

## Purpose
Defines how the project is built and tested on a computer without Maven installed, and which runnable JARs the build produces for the local application, the manager and the worker.

## Requirements

### Requirement: Build without installing Maven

The project SHALL build and run its tests with one command of the Maven Wrapper at the repository root (`mvnw` on Linux, `mvnw.cmd` on Windows), on a computer that has a JDK of version 17 or later and no Maven installed. The wrapper SHALL download a fixed Maven version and verify its checksum.

#### Scenario: Clean build on Windows
- **WHEN** `mvnw.cmd verify` is run at the repository root on a computer with a JDK and without Maven
- **THEN** the wrapper downloads Maven, all modules compile, all tests pass, and the build succeeds

### Requirement: Four modules

The project SHALL consist of the modules `common`, `local-app`, `manager` and `worker` (0009). `local-app`, `manager` and `worker` SHALL each depend on `common`, and on no other module.

#### Scenario: Module list
- **WHEN** the build runs at the repository root
- **THEN** it builds exactly the four modules, `common` first

### Requirement: Java 17 bytecode

Every module SHALL be compiled for Java 17 (0009), also when the JDK that builds it is a later version.

#### Scenario: Built with a newer JDK
- **WHEN** the project is built with JDK 25
- **THEN** the class files are of the Java 17 version, and the JARs run on Java 17

### Requirement: One runnable JAR per component

The build SHALL produce `local-app.jar`, `manager.jar` and `worker.jar`, each containing its component's classes and all of their dependencies, and each runnable with `java -jar <jar>` without a classpath. `local-app.jar` is the `yourjar.jar` of the run command.

#### Scenario: Run the local application JAR
- **WHEN** `java -jar local-app.jar` is run with no arguments
- **THEN** the local application starts, and prints its usage line

#### Scenario: Run the manager and worker JARs
- **WHEN** `java -jar manager.jar` and `java -jar worker.jar` are run with no arguments
- **THEN** each one starts and exits with a settings error that names a missing key, and not with a class-loading error

### Requirement: Service files of dependencies are merged

When several dependencies contain a service registration file with the same name, the runnable JAR SHALL contain one such file with the entries of all of them (0011).

#### Scenario: Two dependencies register services under the same name
- **WHEN** the runnable JARs are built
- **THEN** each service registration file in a JAR lists the entries from every dependency that has that file

### Requirement: The JARs carry no credentials

No JAR, source file, settings example or build file SHALL contain AWS credentials, keys or session tokens.

#### Scenario: Scan before commit
- **WHEN** the repository is scanned for AWS access key IDs, secret keys and session tokens before a commit
- **THEN** nothing is found

### Requirement: SDK version from one place

The AWS SDK for Java v2 version SHALL be 2.57.0, set once for all modules (0009). No module SHALL depend on AWS SDK v1.

#### Scenario: Dependency tree
- **WHEN** the dependency tree of every module is listed
- **THEN** every AWS SDK artifact is of version 2.57.0, and no artifact has the group `com.amazonaws`

### Requirement: Build outputs are not committed

The build outputs, including every JAR, SHALL stay git-ignored. The wrapper SHALL work without a JAR of its own in the repository.

#### Scenario: Status after a build
- **WHEN** the project is built and `git status` is run
- **THEN** no build output appears as a new file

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
