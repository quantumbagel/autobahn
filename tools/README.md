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

The API and secret scanners support `--self-test`. Standalone tests: `python3 -B tools/test_headunit.py`,
`python3 -B tools/test_ui.py` and `python3 -B tools/test_release.py`.

## Working with a device

- [headunit.py](headunit.py) opens the debug build's simulated car display on a desktop using `adb`, `scrcpy` and Tk.
  See [viewer setup](../README.md#developer-tools). It mirrors the display, not the encoded car stream.
- [ui.py](ui.py) records local journeys with `adb`, `emulator`, `ffmpeg` and `ffprobe`. It boots `headfake` read-only
  without snapshots, installs the supplied APK, starts App windows and **clears Autobahn data** for first run. Only use
  `--serial emulator-5554` to attach to a disposable emulator. Attach leaves the APK and app data there.
- For instrumented tests, read the **header** of [check.sh](check.sh) before installing anything. It lists the APKs,
  suite order, companion state and device precautions. Some steps clear app data. Use the documented `am instrument`
  commands, not `connectedDebugAndroidTest`, which removes the test package and its result files.
- [Device checks](../docs/DEVICE_CHECKS.md) covers manual checks. Follow the [evidence rules](../CONTRIBUTING.md#recording-a-test-on-a-device)
  when recording a run.

## Recording journeys

```sh
python3 tools/ui.py run before .scratch/ui/baseline/app-debug.apk apps interrupt --display wide phone --scale 1 5
python3 tools/ui.py run after .scratch/ui/after.apk apps interrupt --display wide phone --scale 1 5
python3 tools/ui.py compare before after
```

Use new run names or add distinct journeys: `panels`, `settings`, then `layout` (landscape only). Other displays are
`compact` (800 × 480 dp) and `tablet`. Try `--night yes --font 1.3`. The last command prints the local HTML path.
Under `.scratch/ui/`, each journey has `summary.json`, screenshots, movies and sheets labelled in milliseconds from
frame one. The sheets omit near-duplicates; `frames.json` indexes every JPEG from 1. Check interruptions in the frames:
`interrupt` keeps the quick reopen, adds a scaled mid-close reopen and checks that five Home taps end in Apps. The
`command_offsets_ms` are guest command starts, not touch delivery times. Emulator timing isn't device performance.

```sh
python3 -B tools/ui.py run windows .scratch/ui/after.apk car interrupt hosted --display wide --scale 1 5
```

Run `divider` by itself with `--display wide --scale 1 5` on `headfake`. It replaces both tiles with Clock and Files,
then batches continuous swipes for a slow drag, flick, two reversals, three quick flicks, overtravel and a catch
aimed at the resize. The summary compares process IDs and records guest uptime before each command. Check the movies:
a timed swipe can miss the grip. These captures contain third-party apps; keep them out of Git.

On `headfake`, `hosted` replaces the Clock tile with Android Clock, opens and closes Apps, then opens Files temporarily.
`car` requires a debug APK and `scrcpy`. It taps the simulated wide display directly, recording its cropped picture and
the phone concurrently (up to 5×). Compare `car.mp4` and `phone.mp4` visually: each has its own time origin and a still
phone can emit very few frames. This checks the display, not the encoded car stream or receiver input.
