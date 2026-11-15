# Spec Delta

## MODIFIED Requirements

### Requirement: Waiting for the done message

After it sends the new task, the local application SHALL receive from its response queue with long polling (0007), with no fixed limit on the time it waits in all (0008), until it receives a done message with its own task ID, and SHALL run the safety net of the `lifecycle-and-cleanup` spec between its receives (0008). It SHALL NOT delete the done message before the HTML is built (0007).

#### Scenario: No message yet
- **WHEN** a receive from the response queue returns no message
- **THEN** the local application receives again

#### Scenario: Its own done message
- **WHEN** the local application receives a done message with its own task ID
- **THEN** it stops waiting and builds the HTML, and the done message is still in the queue while the HTML is built

#### Scenario: The safety net runs while it waits
- **WHEN** the local application has waited for more than one minute
- **THEN** it has read the managers at least once since it sent the new task

### Requirement: terminate is sent at the end whatever failed

When `terminate` was given, the local application SHALL send a `terminate` message, whose client ID is its task ID, to the shared input queue at the end of its run, after a success and after any failed step, except after expired credentials and when the shared input queue does not exist (0005, 0008, 0020). After it, the local application SHALL mark the managers for shutdown, by the `lifecycle-and-cleanup` spec.

#### Scenario: A successful run with terminate
- **WHEN** a run with `terminate` ends successfully
- **THEN** a `terminate` message whose client ID is the task ID of the run is in the shared input queue, after the task folder was deleted, and every manager is marked for shutdown after it

#### Scenario: A failed HTML build with terminate
- **WHEN** a run with `terminate` fails to build the HTML
- **THEN** a `terminate` message is still sent, the managers are marked, and the exit status is 1

#### Scenario: Without terminate
- **WHEN** a run without `terminate` ends, successfully or not
- **THEN** no `terminate` message is sent, and no manager is marked
