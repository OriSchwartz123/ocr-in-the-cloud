# 0019 — The output file and its arguments

- Status: accepted

## Context

- Writing the output file. The client writes the HTML to `outputFileName` at the end of the run, after the done message (0006). A run on AWS takes minutes, so a mistake in the output path found only at the end wastes the whole run. The `local-application` spec, from `project-skeleton`, says that the output file is not checked, since it is written only at the end of the run. Raised as Q7 in the `local-app-local` proposal.
- Checks of the output file argument. The local application checks its arguments before its settings and before any call to AWS (spec `local-application`). Two mistakes in `outputFileName` were accepted until now: an empty name, and the same file as the input file. A third case, an input file with no links, was raised together with them. Raised as Q9 in the `local-app-local` proposal.
- An output file name that is an existing folder. By "Writing the output file" below, the HTML is written to a temporary file and renamed to `outputFileName`, replacing an existing file. If `outputFileName` names an existing empty folder, the rename would replace the folder with the file; if the folder has files in it, the rename would fail at the end of the run. Raised as Q13 in the `local-app-local` proposal.

## Decision

### Writing the output file

- An existing output file is overwritten.
- If the folder of the output file does not exist, the client stops with an error that names the folder. It does not create the folder.
- The folder is checked at startup, together with the other arguments, before any call to AWS. It is checked again when the file is written.
- The HTML is written to a temporary file in the same folder, and then renamed to `outputFileName`.

### Checks of the output file argument

- An empty `outputFileName` is rejected, with an error that names the argument.
- An `outputFileName` that is the same file as `inputFileName` is rejected, with an error that names both. "The same file" is checked on the file system, not by comparing the two strings, so `in.txt` and `./in.txt` are the same file.
- An input file with no links is not decided here. It is decided in `manager-core`, together with how the manager numbers blank lines (`docs/open-questions.md`).

### An output file name that is an existing folder

- An `outputFileName` that is an existing folder is rejected at startup, with an error that names it, together with the other checks of the output file argument (see "Writing the output file" and "Checks of the output file argument" above), before the settings are loaded and before any call to AWS.

## Why

### Writing the output file

- Overwrite: running the same command again works, as with most command-line tools.
- Not creating the folder: a folder that does not exist is usually a typo in the path; creating it would put the output in an unexpected place.
- At startup: a wrong path is found before any AWS work, not after a whole run.
- Temporary file and rename: a client that crashes or stops in the middle never leaves a half-written HTML under the output name. In the same folder, so that the rename stays on the same disk.

### Checks of the output file argument

- Both mistakes would be found only at the end of a run on AWS: an empty name fails when the file is written, and the same file would overwrite the input file with the HTML.
- An input file with no links depends on which lines count as links, which is the manager's numbering.

### An output file name that is an existing folder

- The same reason as the other checks above: a mistake in the path is found before any AWS work, not at the end of a run.
- A folder is never replaced without warning.

## Options considered and rejected

### Writing the output file

- Stopping when the output file exists: running again would need a new name or deleting the file by hand.
- Creating a missing folder: hides a typo.
- Checking only at the end: as the current spec says, but a mistake costs a whole run.
- Writing directly to `outputFileName`: simpler, but a crash leaves a half-written file.

### Checks of the output file argument

- Accepting both and failing at the end: wastes a run, and the second one destroys the input file.
- Deciding now that an input file with no links is rejected: it depends on the rule for blank lines, which is not decided yet.

### An output file name that is an existing folder

- Leaving it: a wasted run, or an empty folder replaced by the file.

## Consequences

### Writing the output file

- Changes the requirement "The input file must exist" of the `local-application` spec, which says the output file is not checked.
- The folder can still disappear between startup and the end; the check when the file is written covers that.

### Checks of the output file argument

- Two new requirements in the `local-application` spec, checked together with the folder of the output file (see "Writing the output file" above).

### An output file name that is an existing folder

- One more requirement in the `local-application` spec.
- A folder created at that name after startup is still caught when the file is written, because the rename onto a folder with files in it fails, and the temporary file is then deleted (see "Writing the output file" above).
