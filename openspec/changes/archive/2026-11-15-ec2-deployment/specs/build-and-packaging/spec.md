## ADDED Requirements

### Requirement: The three JARs are copied to dist

The build SHALL copy `local-app.jar`, `manager.jar` and `worker.jar` to the folder `dist/` at the root of the repository, and git SHALL ignore that folder (0009, "Uploading the JARs"). The client is run from there, as `java -jar dist/local-app.jar`.

#### Scenario: After a build
- **WHEN** `mvnw.cmd clean verify` ends successfully
- **THEN** `dist/` holds the three JARs of that build, and `java -jar dist/local-app.jar` with no arguments prints the usage line

#### Scenario: Not committed
- **WHEN** `git status` is run after a build
- **THEN** nothing under `dist/` is listed
