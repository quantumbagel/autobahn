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
| [api-level-check.py](api-level-check.py) | Both app APKs' compiled DEX against the minimum Android API, including code from JVM modules. It reads the shrunk release with R8's `mapping.txt`. [Exceptions](api-level-allowlist.txt) need a verified runtime guard. |
| [release.py](release.py) | `--verify` checks the release APK for development code and for the license of every library in it, and compares exported components with [release-exported.txt](release-exported.txt). See [Release](../docs/RELEASE.md) for signing. |
| [secret-scan.py](secret-scan.py) | `--all` scans tracked and non-ignored untracked files; `--staged` checks the proposed commit. Review [exceptions](secret-scan-allowlist.txt) rather than exempting real secrets. |

The API and secret scanners support `--self-test`. Standalone tests: `python3 -B tools/test_headunit.py`,
`python3 -B tools/test_ui.py`, `python3 -B tools/test_voice.py`, `python3 -B tools/test_assistant_log.py` and `python3 -B tools/test_release.py`.

## Working with a device

- [headunit.py](headunit.py) opens the debug build's simulated car display on a desktop using `adb`, `scrcpy` and Tk.
  See [viewer setup](../README.md#developer-tools). It mirrors the display, not the encoded car stream.
- [ui.py](ui.py) records local journeys with `adb`, `emulator`, `ffmpeg` and `ffprobe`. It boots `headfake` read-only
  without snapshots, installs the supplied APK, starts App windows and **clears Autobahn data** for first run. Only use
  `--serial emulator-5554` to attach to a disposable emulator. Attach leaves the APK and app data there.
- [voice.py](voice.py) says a list of requests to the debug build through the simulated car, with a synthetic voice and nobody
  speaking, and records what came of each. See [Requests by voice](#requests-by-voice).
- [assistant_log.py](assistant_log.py) fetches and prints what the assistant recorded on a debug build. See [Reading a recording](#reading-a-recording).
- For instrumented tests, read the **header** of [check.sh](check.sh) before installing anything. It lists the APKs,
  suite order, companion state and device precautions. Some steps clear app data. Use the documented `am instrument`
  commands, not `connectedDebugAndroidTest`, which removes the test package and its result files.
- [Device checks](../docs/DEVICE_CHECKS.md) covers manual checks. Follow the [evidence rules](../CONTRIBUTING.md#recording-a-test-on-a-device)
  when recording a run.

## Requests by voice

```sh
VOICE_BASE_URL=https://api.example.com VOICE_KEY=... \
  python3 tools/voice.py .scratch/voice/tasks.jsonl .scratch/voice/run1 --model MODEL --pictures
```

The device's speech engine makes each sentence, the simulated head unit sends it as the car's microphone, and Talk does the rest with
the real recognizer, the real model and the apps on the device. The reply is recorded where the car's speaker would be. `voice.py`
needs the debug build with App windows on, the microphone allowed for Autobahn, and `ffmpeg` and `scrcpy` for `--pictures`. To operate apps,
turn on Autobahn's accessibility service too, after the first run: that turns on the switch in Autobahn that the service needs.

One task a line: `{"id": "site", "say": "Open example dot com in Chrome.", "answers": ["Yes."], "to": ["ALLOW_APP"]}`. Only questions of the
kinds in `to` (`*` for all) get an answer from `answers`; any other gets "Cancel." An empty `say` stays silent. `phone` presses Talk on the phone's display,
which also listens through the car while one is connected. `fresh` starts a new conversation, and `shell` runs commands on the device first.

- **The key stays on the computer.** A forwarder on 127.0.0.1 adds it, for the one model only. The device reaches it with `adb reverse` and knows
  a word that is made for the run and removed after it. The forwarder also keeps to `--per-minute` requests and waits when the service refuses.
- **It really operates the apps on the device,** with the accounts in them. Choose requests that can't send, buy or delete anything.
- The output holds what was said and shown. Keep it in `.scratch/`; only numbers and judgments belong in the evidence.
- It changes the assistant's settings: address, model, search, assisted control and music access. Save `shared_prefs/autobahn_assistant.xml` first if they matter.
- `--search FILE` answers web searches from a JSON list of made-up results.
- `--record` turns on **Record what happens**, so that [the recording](#reading-a-recording) says why a turn went as it did.

Times count from the last word: `tone` is the sound that says it has heard you, `sound` the first of the reply or question, `effect` the last change.
`held_ms` is what the forwarder waited, which is in all of them.

## Reading a recording

```sh
python3 tools/assistant_log.py record on   # or Settings, Assistant, Privacy, Record what happens
python3 tools/assistant_log.py pull
python3 tools/assistant_log.py list
python3 tools/assistant_log.py show        # the newest, or a part of its name; --full for everything
python3 tools/assistant_log.py delete      # on this computer; --device: on the device
```

`show` prints one line for each step with its time: what was heard and said, the model's requests and answers, questions with their answers, app screens with the words that came (`+`) and
went (`−`), touches and whether they counted. `⏳` marks waits over two seconds within a turn. The summary counts the turns by how they ended and lists failures, screens it came back to,
empty replies and what wasn't set up.

- `pull` and `delete --device` use `run-as`, so they need a debug build and USB debugging. `record` writes `files/setup.json` as `voice.py` does and changes no other setting.
- Recordings hold [what somebody said and saw](../docs/PRIVACY_AND_SECURITY.md#recordings-of-the-assistant). They go to `.scratch/assistant-log/`, which only you can open and Git ignores.
  Don't commit one. `testdata/assistant-log.jsonl` is made up: `JournalTest` writes its source to `assistant/build/reports/journal/`.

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

Run `divider` by itself with `--display wide --scale 1 5` on `headfake`. It opens Clock and Files,
then batches continuous swipes for a slow drag, flick, two reversals, three quick flicks, overtravel and a catch
aimed at the resize. The summary compares process IDs and records guest uptime before each command. Check the movies:
a timed swipe can miss the grip. These captures contain third-party apps; keep them out of Git.

On `headfake`, `hosted` opens Android's Clock, opens and closes Apps, then opens Files temporarily.
`car` requires a debug APK and `scrcpy`. It taps the simulated wide display directly, recording its cropped picture and
the phone concurrently (up to 5×). Compare `car.mp4` and `phone.mp4` visually: each has its own time origin and a still
phone can emit very few frames. This checks the display, not the encoded car stream or receiver input.
