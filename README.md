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
### Cleanup script

Run it at the end of every session, and between versions, before new JARs are uploaded (0008, 0012). It has no AWS CLI to depend on; it is a second main class of the same JAR, and reads `config/app.properties` and the credentials file as the client does:
```
java -cp dist/local-app.jar dsp.ocr.localapp.Cleanup [--yes]
```
- It first prints a preview of everything of the system that it is going to terminate or delete, in `us-east-1` and `us-west-2`, and changes nothing. It deletes only after you type `yes`, or at once with `--yes`. Any other answer deletes nothing and the status is 1.
- It terminates (never stops) every instance with the tag `dsp-ocr:role` and waits up to 5 minutes until all are `terminated`; deletes every queue named `dsp-ocr-*`, including the shared input queue; deletes every object of the bucket (`tasks/`, `jars/`, `logs/`), and the buckets `dsp-ocr-test-*` that tests left. The bucket of `s3.bucket` stays, empty. It never touches a machine image, and never launches an instance.
- At the end it lists what of the system is left, and exits with status 0 only if nothing is. Every other status is 1.
- **Download the logs from `logs/` first** if you need them: the script deletes them (0024).
- **Wait a minute before running a client again:** SQS does not allow a queue to be created with the name of a queue deleted in the last 60 seconds, so a client started sooner fails on `dsp-ocr-input`. The next client uploads the JARs again, about 107 MB.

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
