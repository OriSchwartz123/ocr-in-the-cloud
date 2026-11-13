# 0002 — Manager registry and heartbeat

- Status: accepted

## Context

The client must check whether there is an available manager — active and serving fewer than manager-clients-n clients — and launch one if there is none (assignment p. 2). A place is needed that every client can read, that the managers update, and that also reflects a manager that crashed.

## Decision

- Each manager tags its own instance in EC2: manager role, current number of clients, capacity (manager-clients-n), status active or shutting-down, and a heartbeat timestamp.
- The client reads the tags only to decide whether to launch a new manager: it launches one if there is no manager that is running, not shutting down, with a live heartbeat and with free capacity.
- Heartbeat: a dedicated thread in the manager updates the timestamp every 30 seconds. Liveness is checked by a change in the value between checks, and not by comparison to the checker's clock. A manager is considered dead if the value has not changed in three consecutive checks.

## Why

- Each manager tags only itself, so there are no overwrites; an instance that died disappears from the list of running instances; one call provides all the information; the assignment suggests tags to identify a manager (assignment pp. 6–7).
- Checking by change eliminates the problem of clock differences between machines, which the assignment warns about (assignment p. 5).
- A dedicated thread and a threshold of several misses: it is impossible to distinguish with certainty between a component that died and a component that is slow; one can only reduce the error.

## Options considered and rejected

- One file in S3: a write replaces the entire file, and managers overwrite each other.
- A file per manager in S3: a stale record remains when a manager dies.
- RDS or DynamoDB: an additional service; RDS costs money and is not stopped at the end of a session.
- A manager that launches managers: contradicts the assignment, in which the client launches a manager, and can create a chain of managers.
- Clients that update each other: they have no shared memory, and a new client did not exist when the update was sent.
- The instance state in EC2 as proof that the manager is alive: does not detect an instance that is running while the software on it is not.
- Comparing the timestamp to the checker's clock: fragile because of clock differences.

## Consequences

- A tag update is not immediately visible to everyone (to verify in the documentation), so the tag is a hint and not a guarantee.
- Every client makes a call to EC2; with a million clients this will hit the API rate limit.
