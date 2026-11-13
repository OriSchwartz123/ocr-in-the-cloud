# 0004 — Manager parameters

- Status: accepted

## Context

worker-files-n and manager-clients-n are parameters of each local application. Different clients served by the same manager can send different values, and the assignment does not say whose values the calculation is based on.

## Decision

- The client that launched the manager sets its worker-files-n and its manager-clients-n.

## Why

- Less state to manage in the manager, with no separate calculation per task.

## Options considered and rejected

- n per task, separately: requires a calculation per task.
- The smallest n among the clients: one client makes it more expensive for everyone.

## Consequences

- A client that joins an existing manager is served according to an n it did not choose. To be mentioned in the README.
