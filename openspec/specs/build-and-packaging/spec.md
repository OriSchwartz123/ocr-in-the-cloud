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
