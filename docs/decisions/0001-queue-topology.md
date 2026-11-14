# 0001 — Queue topology

- Status: accepted

## Context

The system has four message flows: new task, image task, OCR result and done. The assignment allows choosing the number of queues and asks for a justification (assignment p. 3). Several clients run in parallel, and there can be several managers.

### The names of the queues

- The decisions above fix which queues exist and who creates them, and that the cleanup script deletes orphaned response queues by name prefix. 0005 says that the name of the response queue is based on the UUID. The names themselves were not decided, and the tests against AWS need queues of their own that are never the system's real queues. Raised as Q2 in the `sqs-s3-plumbing` proposal.

### Creating the worker queue before the manager exists

- The decision above leaves the names of the worker queue and the results queue to the change that creates them, `manager-core`. The tests of `worker-loop` need both queues before there is a manager, and the visibility timeout of the worker queue, 60 seconds (0007), is set when the queue is created. Raised as Q2 in the `worker-loop` proposal.

### The names of the worker queue and the results queue

- "Creating the worker queue before the manager exists" left the product's names to `manager-core`, and said they need a manager ID, which was not defined. Raised as Q4 in the `manager-core` proposal.

## Decision

- One input queue, shared by all managers. A manager receives a task only when it has free capacity. While working on a task, it keeps the task's message invisible and extends its visibility timeout with a heartbeat, and deletes it only after it has sent the done message to the client.
- A worker queue per manager.
- A results queue per manager. Its queue URL is passed to the worker when the worker is launched.
- A response queue per client. The client creates it before sending a task, includes its queue URL in the task message, and deletes it after it has received a response.
- Creation and deletion of the queues:
  - Shared input queue: the client creates it if it does not exist, the same way it creates the bucket. This way the client can send a task even before the manager has started up. We may assume there are no races between clients (assignment p. 8). Only the cleanup script deletes it, because it is shared by all managers.
  - Worker queue and results queue of each manager: the manager creates them when it starts up, before it launches workers, because the workers receive the queue URLs when they are launched. They are deleted by the manager when it shuts down, by a worker that discovers its manager is dead, or by the cleanup script.
  - Response queue of each client: the client creates it before it sends a task, and deletes it after it has received a response. The cleanup script deletes queues left over by clients that crashed.

### The names of the queues

- Every queue name starts with a fixed system prefix in the code, `dsp-ocr`. It is not a setting.
- The shared input queue is `dsp-ocr-input`. The response queue of a client is `dsp-ocr-response-<task ID>`.
- One class in the shared module builds every name from a prefix it is given. The product gives `dsp-ocr`. The tests against AWS give `dsp-ocr-test-<run ID>`, with a run ID that is new in every run.
- The names of the worker queue and the results queue are set by the change that creates them, with the same prefix.

### Creating the worker queue before the manager exists

- The shared module has a method that creates a worker queue with a visibility timeout of 60 seconds, and a method that creates a queue with the default visibility timeout, used for the results queue. Both take the full name from their caller.
- `worker-loop` adds both methods, and its tests give names with the run's prefix. `manager-core` decides the product's names and calls the same methods.
- The worker never builds a queue name: it gets the URLs of both queues as arguments (0011, "The worker's queue URL arguments").

### The names of the worker queue and the results queue

- The manager generates a UUID at startup, its manager ID, and logs it.
- Its worker queue is `dsp-ocr-worker-<manager ID>` and its results queue `dsp-ocr-results-<manager ID>`, with the ID in its standard string form, built by the same class as the other names.
- The same on a local computer and on EC2. `ec2-deployment` may also put the ID in a tag of the instance.

## Why

- Principle: a shared queue fits when every consumer can handle every message. In the input queue this holds — every manager can handle every task. In the response queue it does not hold — each response has one client.
- Shared input queue: the manager-clients-n limit is maintained by itself, because a full manager simply does not receive; a task of a manager that crashed returns to the queue and another manager takes it; there is no risk window when a manager shuts down; it matches "special SQS queue", in the singular, in the assignment p. 2.
- Worker queue and results queue per manager: each manager scales its own workers up and down, and the results come back to it without routing. Each worker belongs to one manager, so there is no need for a queue URL in every message.
- Response queue per client: the cost per client does not depend on the number of clients.

### The names of the queues

- A constant in the code: no new setting, so the six settings and the user-data arguments do not change, and the cleanup script's prefix is a constant.
- One class with the prefix as a parameter: the tests use exactly the code of the product, and never touch the real shared input queue, which real managers read.
- The lengths fit the SQS limit of 80 characters: a response queue is 53 characters, and a response queue of a test is 67.

### Creating the worker queue before the manager exists

- The 60 seconds of 0007 are in the product's code, and are tested against AWS before the manager exists.
- Nothing about the names is decided before the change that owns them.

### The names of the worker queue and the results queue

- No call to AWS is needed to get the ID, and the code is the same on a computer and on EC2.
- The lengths fit the SQS limit of 80 characters: with the prefix of a test run, the results queue is 66 characters, shorter than a test's response queue.

## Options considered and rejected

- Input queue per manager: worked, but required a "full" message back to the client, left an orphaned queue when a manager died, and created a window in which a task is dropped while a manager is shutting down.
- Worker queue shared by all managers: the results need to find the right manager.
- A return queue URL inside every worker message: unnecessary.
- A shared response queue, in which a client releases messages that are not its own: with C waiting clients, each message is received about C times; it conflicts with receive counting; not scalable.
- Several fixed response queues, with assignment by a hash of the client ID: reduces the waste but does not eliminate it.
- Checking S3 instead of a done message: deviates from the assignment.
- A "postman" component with an open socket: the assignment requires communication only through SQS and S3; a single point of failure; takes an instance from the cap.
- AWS temporary queues: save only when one process sends many requests; in our case each client sends one request.
- Limiting the length of a queue: does not exist in SQS.

### The names of the queues

- A seventh setting for the prefix: changes the list of settings and every place that counts six, and adds one more value that every component must agree on.
- A prefix derived from the bucket name: ties two unrelated things together, and the naming rules differ (a bucket name may contain `.`, a queue name may not).

### Creating the worker queue before the manager exists

- Deciding the names now, for example `dsp-ocr-worker-<manager ID>` and `dsp-ocr-results-<manager ID>`: needs a manager ID, which is not defined yet.
- Creating the queues in the tests with direct SDK calls: the 60 seconds would be in test code only, until `manager-core`.

### The names of the worker queue and the results queue

- The EC2 instance ID on EC2, and a UUID on a local computer: the console would show the owner of a queue at once, but there would be two forms of ID, and a local run would test the other one.

## Consequences

- A task may reach two managers because of at-least-once delivery. After the first done message, the client deletes its response queue, so a second done message never reaches it: either it is deleted together with the queue, or sending it fails because the queue no longer exists. A manager whose done message fails for this reason ignores the error and does not crash.
- A 12-hour cap per task, matching the visibility timeout cap.
- Queue per client: a client that crashed leaves an orphaned queue, which the cleanup script deletes by name prefix. To verify: whether there is a limit on the number of queues in the account.

### The names of the queues

- Two separate deployments in one account and region would share their queues. The assignment has no such case.
- The cleanup script deletes by the prefix `dsp-ocr-`, which also catches what a test run left.

### Creating the worker queue before the manager exists

- The two methods have no caller in the product until `manager-core`.

### The names of the worker queue and the results queue

- The console does not show which instance owns a queue until the ID is in a tag. The manager's log names the ID and both queues.
