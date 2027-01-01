<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# GitHub Actions

[check.yml](check.yml) runs `tools/check.sh` on every pull request and on `main`, the same script you run yourself. If
you want to change what's checked, change [the script](../../tools/check.sh). Tests that need a device don't run here.

If a run fails, download `reports` at the bottom of its page. It's there for seven days. To see the failure on your
own computer, run `tools/check.sh` from the [root of the repository](../../README.md#build-it).
