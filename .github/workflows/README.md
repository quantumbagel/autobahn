<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# GitHub Actions

[check.yml](check.yml) runs on pull requests and pushes to `main`. A newer run for the same Git ref cancels the older
one. The job has read-only access to repository contents.

The runner sets up Java and the Android SDK, then calls [the same checks as a local build](../../tools/README.md).
Change the checks in [`tools/check.sh`](../../tools/check.sh); change runner setup and report handling here.
Instrumented tests don't run in this workflow.

If the job fails, look for the `reports` artifact on the run. It collects `*/build/reports/` and expires after seven
days. To reproduce the checks locally, run `tools/check.sh` from the [repository root](../../README.md#build-and-test).
