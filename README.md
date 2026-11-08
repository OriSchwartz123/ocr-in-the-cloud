# Assignment 1: OCR in the Cloud

Distributed System Programming, BGU — due 22/11.

> Skeleton. Every section marked TODO is required by the assignment's submission rules.

## Students
| Name | ID |
|------|----|
| TODO | TODO |

## How to run
```
java -jar <jar> inputFileName outputFileName manager-clients-n worker-files-n [terminate]
```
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
- Are all workers working hard? Why: TODO
- Manager responsibilities vs. worker responsibilities: TODO
- What "distributed" means here; does anything wait on anything else: TODO
