# Summary: Amazon SQS visibility timeout

Source: the `SQS` developer guide, the page `Amazon SQS visibility timeout`. The assignment requires reading it, understanding it and using it.

## The core idea

When a consumer reads a message from a queue, the message is not deleted. It stays in the queue, but becomes invisible to other consumers for a configured period of time – this is the `visibility timeout`. The purpose is that only one consumer processes the message at any moment. After processing has finished, the consumer is responsible for deleting it, with an explicit call to `DeleteMessage` or with automatic deletion that some `SDK`s offer.

## What it is used for

Four uses: handling long tasks without another consumer taking them in the middle; retry mechanisms; coordination between components in a distributed system according to the processing times of each one; and efficient use of resources.

## Setting the time

The count starts the moment the message is delivered to the consumer. The default is 30 seconds. It can be changed for the whole queue, or set for a single message without changing the queue. The `ChangeMessageVisibility` action allows extending or shortening it along the way.

## In-flight messages

A message that was read and not yet deleted is called "in flight". In a standard queue there is a limit of about 120 thousand of these. When the limit is reached, with `short polling` an error is returned, and with `long polling` new messages are simply not returned until the number goes down. The recommendations: delete quickly, monitor, and spread the load over additional queues or consumers.

## Standard queues versus FIFO

In both, the mechanism prevents parallel processing of the same message, but **there is no absolute guarantee that a message will not be delivered twice**, because of the "at-least-once" delivery model. In `FIFO` queues there is in addition a strict order within a message group: the next message in the group is not available until the current one has been deleted or its time has run out.

## Handling failures

If a message was not deleted by the time the timeout ran out – because of an error, a crash or a disconnection – it returns to the queue, and the same consumer or another consumer can retry. This way messages are not lost. On the other hand, a time that is too long delays the retry.

## Changing and releasing

The time can be extended or shortened as needed, and a message can be released immediately by setting the time to zero – if the consumer decided not to process it.

## The three main recommendations

1. **Matching the time** to the maximum typical processing time. If it is unknown, start short and extend with a heartbeat mechanism that extends the time from time to time
2. **A cap of 12 hours** from the first receipt; extension does not reset it. Work longer than that should be broken into stages
3. **A dead-letter queue** for messages that fail again and again, so that they do not circulate in the main queue

## Related decisions

- **`docs/decisions/0001-queue-topology.md`** – duplicates; shared queue
- **`docs/decisions/0003-worker-scaling-and-caps.md`** – the limit on in-flight messages; scalability
- **`docs/decisions/0007-message-handling-and-failures.md`** – deletion order; visibility timeout values; long polling; receive count
- **`docs/decisions/0008-lifecycle-terminate-and-recovery.md`** – releasing messages on shutdown; manager crash
- **Stuck worker** – see `docs/open-questions.md`

## Expected exam questions

**What happens to a message when a worker reads it?**
It stays in the queue and invisible to others, until the worker deletes it or the time runs out.

**What happens if a worker dies in the middle?**
It will not delete the message, the time will run out, and the message will return to the queue – another worker will take it.

**Does the visibility timeout guarantee that a message is processed only once?**
No. Because of the "at-least-once" delivery model, a message can arrive twice. So the system must handle duplicates.

**How did you choose the time?**
Answer according to a processing time that we measured, and according to the recommendation to start short and extend with a heartbeat if needed.

**What do you do with a message that crashes a worker again and again?**
A dead-letter queue – and explain how that image still appears in the client's output.

**Why not simply set a very long time?**
Because if a worker dies, its message will not return to the queue until the time runs out – and the client's whole task will be delayed.
