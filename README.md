# Assignment 1: OCR in the Cloud

Distributed System Programming, BGU — due 22/11.

> Skeleton. Every section marked TODO is required by the assignment's submission rules.

## Students
| Name | ID |
|------|----|
| TODO | TODO |

## How to run
```
java -jar dist/local-app.jar inputFileName outputFileName manager-clients-n worker-files-n [terminate]
```
`mvnw.cmd clean verify` copies `local-app.jar`, `manager.jar` and `worker.jar` to `dist/`. Run the client from there: it uploads `manager.jar` and `worker.jar` from its own folder to S3 when it has to launch a manager (0009).
TODO: prerequisites, AWS Academy setup, how credentials are provided (without exposing them).

## How the system works
TODO: full flow, local app -> manager -> workers -> back. See `docs/architecture.md`.

## Run report (mandatory)
- AMI: TODO
- Instance type: TODO
- `worker-files-n` used: TODO
- Time to finish on the sample input: TODO

## Mandatory requirements — answers
Each answer should point to the decision record in `docs/decisions/` that justifies it.

- Security (credentials): TODO
- Scalability (1M / 2M / 1B clients): TODO
- Persistence and failures (node dies, node stalls, broken communication): TODO
- Threads (where used, where deliberately not): TODO
- Multiple clients at once (tested how, results): TODO
- Termination (what gets closed, in what order): TODO
- System limitations (19 instances, Academy session, SQS limits): TODO
  - Known limitation (0002, 0008): a client whose task is running at a manager that another client marked for shutdown (`terminate`) finds no live manager, and its safety net may launch an unnecessary manager. That manager receives no task, because the task is held by the marked manager, which finishes it, and it shuts down after 5 minutes with no clients. Correctness is not affected; the cost is one instance for about 5 minutes.
  - Known limitation (0013, `docs/experiments/ec2-measurement.md`): the size limits of an image, 10 MB and 25 million pixels, bound the memory and the file but not the time. An image just under 10 MB with a lot of detail (noise is the worst case) took 3.9 minutes of OCR and 730 MB on a computer with 24 CPUs, and on a `t3.small` gave no result in 12 minutes, most probably passing the 5 minutes per message of 0021 and returning to the queue. An image of 25 million pixels takes about 1 to 10 seconds.
- Are all workers working hard? Why: TODO
- Manager responsibilities vs. worker responsibilities: TODO
- What "distributed" means here; does anything wait on anything else: TODO
