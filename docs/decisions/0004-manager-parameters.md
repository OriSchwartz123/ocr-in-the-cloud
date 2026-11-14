# 0004 — Manager parameters

- Status: accepted

## Context

worker-files-n and manager-clients-n are parameters of each local application. Different clients served by the same manager can send different values, and the assignment does not say whose values the calculation is based on.

### How the manager gets the two values

- The decision above says that the client that launched the manager sets them, but not how they reach the manager. Each new task message also carries the two values of its own client (0005). Raised as Q5.1 in the `manager-core` proposal.

## Decision

- The client that launched the manager sets its worker-files-n and its manager-clients-n.

### How the manager gets the two values

- Two arguments that only the manager knows, like the worker's own (0011, 0014): `manager.clients.n=<n>` and `worker.files.n=<n>`. Both are required, each appears once, and each is a positive integer. They are not shared settings and not keys of `config/app.properties`.
- In `ec2-deployment` the launching client puts them in the manager's user-data. On a local computer they are given by hand.
- `manager-core` uses manager-clients-n; worker-files-n is checked and kept for the scaling of `ec2-deployment` (0003).
- The values in a new task message are not used by the manager.

## Why

- Less state to manage in the manager, with no separate calculation per task.

### How the manager gets the two values

- Exactly the decision above: with a shared input queue, the first task a manager receives is not always from the client that launched it (0001).
- The manager's command line is complete now, and does not change again in `ec2-deployment`.

## Options considered and rejected

- n per task, separately: requires a calculation per task.
- The smallest n among the clients: one client makes it more expensive for everyone.

### How the manager gets the two values

- Only `manager.clients.n` now, and `worker.files.n` in `ec2-deployment`: no argument without a use, but the arguments change again later.
- The values of the first new task the manager receives: no argument, but against the decision above.

## Consequences

- A client that joins an existing manager is served according to an n it did not choose. To be mentioned in the README.

### How the manager gets the two values

- One argument, `worker.files.n`, has no use until `ec2-deployment`.
