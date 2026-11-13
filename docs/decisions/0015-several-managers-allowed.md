# 0015 — Several managers in parallel are allowed and required

- Status: accepted

## Context

The assignment does not say whether more than one manager may run at the same time. The open question "Are several managers in parallel allowed?" was to be asked in class. The existing design already assumed several managers (0001, 0002, 0003, 0008): a shared input queue, a manager registry, a per-manager worker cap, and recovery when a manager crashes.

## Decision

- Several managers running in parallel are allowed, and the system must support them.
- The course staff will run tests that cause 2, and even 3, managers to run at the same time. The system must work correctly in these runs, within the global instance cap and the AWS Academy limits (`docs/aws-academy-constraints.md`).

## Why

- This answer comes from the class, so it is a requirement and not a design choice.
- It confirms the direction already taken in 0001, 0002, 0003 and 0008, so no earlier decision changes.

## Options considered and rejected

- Allowing only one manager at a time: contradicts the tests that the staff will run.

## Consequences

- "Testing two clients in parallel" in `docs/open-questions.md` (Testing and submission) must also cover 3 managers at once, and the per-manager worker cap of 0003 (global cap − 3) must hold when 3 managers share the global instance cap.
- Every later change that touches the manager, the registry, the queues or the scaling must be checked against 2 and 3 managers in parallel.
