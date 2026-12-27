<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Developer tools

Run these commands from the [repository root](../README.md#prerequisites). For a documentation change, run
`python3 tools/check-docs.py`. For a code change, start with the owning module's tests. The full local and
[CI](../.github/workflows/README.md) check is `tools/check.sh` (`tools/check.sh --offline` with a populated Gradle cache).

## Checks

[check.sh](check.sh) runs JVM and Android unit tests, lint, debug and release builds, then the checks below.
It stops at the first failure. It **does not** run device tests.

| Script | What it checks |
| --- | --- |
| [check-docs.py](check-docs.py) | Local Markdown links and headings in tracked and non-ignored untracked files, without network access |
| [api-level-check.py](api-level-check.py) | Both app APKs' compiled DEX against the minimum Android API, including code from JVM modules. [Exceptions](api-level-allowlist.txt) need a verified runtime guard. |
| [release.py](release.py) | `--verify` checks the release APK for development code and compares exported components with [release-exported.txt](release-exported.txt). See [Release](../docs/RELEASE.md) for signing. |
| [secret-scan.py](secret-scan.py) | `--all` scans tracked and non-ignored untracked files; `--staged` checks the proposed commit. Review [exceptions](secret-scan-allowlist.txt) rather than exempting real secrets. |

The API and secret scanners support `--self-test`. The viewer and release tools have standalone tests:
`python3 -B tools/test_headunit.py` and `python3 -B tools/test_release.py`.

## Working with a device

- [headunit.py](headunit.py) opens the debug build's simulated car display on a desktop using `adb`, `scrcpy` and Tk.
  See [viewer setup](../README.md#developer-tools). It mirrors the display, not the encoded car stream.
- For instrumented tests, read the **header** of [check.sh](check.sh) before installing anything. It lists the APKs,
  suite order, companion state and device precautions. Some steps clear app data. Use the documented `am instrument`
  commands, not `connectedDebugAndroidTest`, which removes the test package and its result files.
- [Device checks](../docs/DEVICE_CHECKS.md) covers manual checks. Follow the [evidence rules](../CONTRIBUTING.md#recording-a-test-on-a-device)
  when recording a run.
