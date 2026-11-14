# 0002 — Manager registry and heartbeat

- Status: accepted

## Context

The client must check whether there is an available manager — active and serving fewer than manager-clients-n clients — and launch one if there is none (assignment p. 2). A place is needed that every client can read, that the managers update, and that also reflects a manager that crashed.

### The client's check of the heartbeat

- The decision above checks liveness by a change of the value between checks, and calls a manager dead after three checks with no change. A client that starts reads the tags once, and one read shows no change; following the decision as written, a client would wait up to about 90 seconds at startup whenever a manager exists. Raised as Q2 in the `ec2-deployment` proposal.

### The tags

- The decision above names what a manager tags, but not the keys or the values. 0003 counts "the system's" instances, 0001 allows the manager ID in a tag, and the cleanup script terminates "instances with the system's tags" (0008). The pattern in `code-examples/` tags an instance with `CreateTags` after `RunInstances`. Raised as Q5 in the `ec2-deployment` proposal.

## Decision

- Each manager tags its own instance in EC2: manager role, current number of clients, capacity (manager-clients-n), status active or shutting-down, and a heartbeat timestamp.
- The client reads the tags only to decide whether to launch a new manager: it launches one if there is no manager that is running, not shutting down, with a live heartbeat and with free capacity.
- Heartbeat: a dedicated thread in the manager updates the timestamp every 30 seconds. Liveness is checked by a change in the value between checks, and not by comparison to the checker's clock. A manager is considered dead if the value has not changed in three consecutive checks. For the client this was changed: see "The client's check of the heartbeat" below.

### The client's check of the heartbeat

- A change of this decision, for the client only. The heartbeat value is the manager's clock time ("The tags" below). The client reads the tags once, and a manager's heartbeat is live if its time is within the last 90 seconds by the clock of the client's computer.
- The workers still check liveness by a change of the value, with no comparison of clocks, as the decision above says (item 10 of `docs/roadmap.md`).

### The tags

- The keys: `dsp-ocr:role` (`manager` or `worker`); `dsp-ocr:manager-id` (on a manager its own ID, on a worker the ID of the manager that launched it); `dsp-ocr:clients`; `dsp-ocr:capacity`; `dsp-ocr:status` (`active` or `shutting-down`); `dsp-ocr:heartbeat`; and `Name`, for the console.
- The heartbeat value is the time by the manager's clock.
- The tags that the launcher knows are set in the `RunInstances` request itself (`TagSpecifications`), not by `CreateTags` after it. This differs from the pattern in `code-examples/`.

## Why

- Each manager tags only itself, so there are no overwrites; an instance that died disappears from the list of running instances; one call provides all the information; the assignment suggests tags to identify a manager (assignment pp. 6–7).
- Checking by change eliminates the problem of clock differences between machines, which the assignment warns about (assignment p. 5).
- A dedicated thread and a threshold of several misses: it is impossible to distinguish with certainty between a component that died and a component that is slow; one can only reduce the error.

### The client's check of the heartbeat

- One read: a client does not wait at startup when a manager exists.
- The price is a comparison between the clock of the client's computer and the clock of the manager's instance. Both are synchronized over the network, and 90 seconds, three heartbeat intervals, is a large margin against the difference between them.
- The workers keep the check by change: they check again and again for as long as they run, so the check by change costs them no waiting, and they compare no clocks.

### The tags

- A common prefix `dsp-ocr:` marks every key of the system, as the prefix `dsp-ocr` marks its queues (0001); the manager ID on the workers lets the console, the tests and the cleanup find a manager's workers.
- The heartbeat as a time: readable in the console, and needed by the client's check above; the workers compare only its change.
- Tags in `RunInstances`: an instance is never seen without its tags, so it is always counted (0003) and always found by the cleanup; with `CreateTags` after the launch there is a window in which the instance is not counted, and an instance with no tag if the second call fails.

## Options considered and rejected

- One file in S3: a write replaces the entire file, and managers overwrite each other.
- A file per manager in S3: a stale record remains when a manager dies.
- RDS or DynamoDB: an additional service; RDS costs money and is not stopped at the end of a session.
- A manager that launches managers: contradicts the assignment, in which the client launches a manager, and can create a chain of managers.
- Clients that update each other: they have no shared memory, and a new client did not exist when the update was sent.
- The instance state in EC2 as proof that the manager is alive: does not detect an instance that is running while the software on it is not.
- Comparing the timestamp to the checker's clock: fragile because of clock differences. Still rejected for the workers; the client uses it since "The client's check of the heartbeat".

### The client's check of the heartbeat

- The client reads again until the value changes, or three intervals pass, as the decision above is written: up to about 90 seconds of waiting at every startup when a manager exists.
- One read with no check of the heartbeat: a manager whose instance runs while its process does not would be chosen, and found only by the client's safety net (item 10).
- One more read after one interval, with one change enough: about 30 seconds of waiting at startup, and one interval with no change does not prove that a manager is dead.

### The tags

- Keys with no prefix (`role`, `status`): could clash with tags that are not the system's.
- A counter as the heartbeat: enough for the workers, but the client's check needs a time.
- `CreateTags` after `RunInstances`, as in `code-examples/`: see Why.

## Consequences

- A tag update is not immediately visible to everyone (to verify in the documentation), so the tag is a hint and not a guarantee.
- Every client makes a call to EC2; with a million clients this will hit the API rate limit.

### The client's check of the heartbeat

- "Not by comparison to the checker's clock" now holds for the workers only. A client whose computer clock is far off judges wrongly: a clock behind the manager's lets a dead manager look live for longer, and the client's task waits for the safety net (item 10); a clock ahead of it by more than about 90 seconds makes every manager look dead, so the client launches another manager, which 0015 allows, at the cost of an instance.

### The tags

- The launcher sets only the tags it knows; the manager writes the rest of its own tags at startup (its ID, which it generates then, 0001). Which tags a newly launched manager has before its first heartbeat, and how a client judges it, is Q21 of the `ec2-deployment` proposal.
