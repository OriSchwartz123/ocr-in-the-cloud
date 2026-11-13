# AWS Academy Learner Lab environment constraints

Source: the `Readme` of the `Learner Lab`, last updated 2025-06-24. These are facts about the environment, not design decisions. The constraints may change – verify again before submission.

## Instance constraints – most critical

- At most **9 running instances at the same time in each region**, regardless of size. Instances beyond that will be shut down automatically
- At most **32 vCPUs** at the same time
- **20 or more instances at the same time – the account is deactivated and all resources are deleted immediately.** This is the explanation for the cap of 19 in the assignment
- What this means: in one region, the practical cap is **9 instances including the manager**. The cap of 19 in the assignment is the safety limit, not the target
- Allowed instance types: `nano`, `micro`, `small`, `medium`, `large`. Only `On-Demand`

## Regions

- Only `us-east-1` and `us-west-2`
- The key pair `vockey` is available only in `us-east-1`

## Permissions

- Users, groups or roles cannot be created
- The role `LabRole` and the instance profile `LabInstanceProfile` exist in advance. When it is attached to an instance, software running on it gets access to other services
- Both `SQS` and `S3` are listed as services that can work with `LabRole`

## Machine images

- Launching instances from machine images in the region is allowed, including `My AMIs` – that is, machine images you created yourselves
- Machine images from `AWS Marketplace` are forbidden
- The document does not say explicitly that creating a machine image is allowed. The `My AMIs` list implies that it is. Verified by trying: creating a machine image is allowed (`docs/experiments/aws-environment-test.md`)

## Sessions and budget

- A session lasts **four hours**, and the timer can be reset by clicking `Start Lab` again
- At the end of a session, **running instances are stopped, and restarted automatically at the start of the next session**, with a new public `IP` address
- **A budget of 50 dollars. Exceeding it – the account is deactivated and all the work is deleted**
- The spending data is updated every 8 to 12 hours, so it is not suitable for detecting an instance you forgot
- `Reset` deletes everything and does not reset the budget
- The `Tag Editor` tool shows all the resources that exist in the account in both regions

## Ask in class

- Do the graders expect us to work with a cap of 9 in one region, or to deploy across both regions?
