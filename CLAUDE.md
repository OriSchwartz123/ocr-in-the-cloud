# Notes for AI assistants working in this repo

## Context

- Graded university coursework (DSP Assignment 1, "OCR in the Cloud"), examined frontally and graded individually. The student must understand and be able to justify every line.

## Sources of truth, in this order

1. The assignment's hard requirements: `openspec/config.yaml` (context).
2. AWS Academy constraints: `docs/aws-academy-constraints.md`.
3. Design decisions: `docs/decisions/`. These are final.
4. Architecture and protocol: `docs/architecture.md`, `docs/message-protocol.md`.
5. Terminology: `docs/glossary.md`. Use only these terms.

## Rules for decisions

- Never contradict a decision in `docs/decisions/`. If implementing something seems to require changing a decision, stop and explain why, with options and trade-offs.
- If something is not covered by a decision, or is listed in `docs/open-questions.md`, do not choose silently. Present the options with pros and cons, and wait for the student to decide. Then record the decision and remove the item from `docs/open-questions.md`:
  - A design decision goes in `docs/decisions/`, in the same structure as the existing ones, with one file per topic. Open a new numbered file only for a new topic. Small related decisions go into the same file, each under its own subheading within each section, with its reasoning and rejected options kept.
  - A decision about the process of the work (the order of changes, the scope of a change, how a change is tested or reached) is not a design decision. Record it in the proposal of the change it concerns, with its context, reasoning and rejected options, and not in `docs/decisions/`.

## Workflow

- Work spec-first with OpenSpec: propose → review → apply → archive. No code that is not traced to an approved change.
- Follow `docs/roadmap.md` for the order of changes.
- Each change must be testable locally before it is tested on AWS (assignment p. 5).
- After applying a change, summarize what was implemented and why, in terms the student can explain in the exam, with references to the relevant decisions.
- Never run apply on a change, and never archive one, unless the student explicitly asks for it.
- During apply, stop before the first task marked **[AWS]** and wait for the student's approval.
- If a test against AWS fails, stop and show the error. Do not fix it on your own.
- When something is not covered by a decision, record it as an open question with the options and their pros and cons, and wait for the student's answer (see "Rules for decisions").
- Committing: first scan the changes for credentials (see "Safety"). Then stage only the changed files, each by its name, never `git add -A` or `git add .`. Then commit and push.
- Edit files with the editing tools, not with scripts that rewrite a whole file. If a script is used anyway, check afterwards that the file is not empty and that its diff contains only the planned change.
- Before running a single module with `-pl`, first run `mvnw.cmd install`. Otherwise Maven uses an old version of `common` from `~/.m2`, and the build fails or tests an old version.
- Exception: `spikes/` holds throwaway experiments that are not part of the product. They don't need an OpenSpec change. Each spike records its method and results in `docs/experiments/`, and any decision based on it is recorded in `docs/decisions/`.

## Code

- Base AWS SDK usage on the patterns in `code-examples/` (client creation, EC2, S3, SQS). Do not copy hard-coded values from it. If a pattern there conflicts with a decision, follow the decision and point out the conflict.
- Use the SDK versions in `openspec/config.yaml`. If `code-examples/aws-project/pom.xml` uses different versions, point it out and ask.
- Java + Maven, multi-module per 0009.

## Safety

- Never put AWS credentials, keys or session tokens in code, config, scripts, messages, IDE run configurations or commits. Credentials come only from the standard AWS credentials file (local application) or `LabInstanceProfile` (cloud), per 0009.
- Never launch EC2 instances beyond the configured global instance cap, and never write code that could exceed 19 concurrent instances. 20 or more deactivates the AWS Academy account.
- Before every commit, scan for credentials and stop if anything is found.

## Communication

- The student writes in Hebrew. Reply in Hebrew. When mixing Hebrew and English: wrap English terms in backticks, never start a line with an English word, and avoid tables that mix Hebrew and English in the same cell.
