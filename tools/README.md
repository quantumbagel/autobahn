<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Tools

Scripts for checking your work and for trying Autobahn on a device. Run them from the root of the repository. You need
Python 3, and `adb` for anything with a device. Each one explains its options with `--help`.

## Checks

```sh
tools/check.sh              # everything, before you open a pull request
tools/check.sh --offline    # the same, if Gradle has downloaded everything before
```

That runs the tests that need no device, lint, the builds and the scripts below, and stops at the first problem.
GitHub runs the same. While you work, the tests of your own module are enough. For documentation, run this one:

```sh
python3 tools/check-docs.py
```

It finds broken links. The others, in case one of them stops you:

- `secret-scan.py` looks for keys, passwords and real positions. If it finds something harmless, add it to
  [secret-scan-allowlist.txt](secret-scan-allowlist.txt). Never do that with a real secret. Use `--staged` before a
  commit.
- `api-level-check.py` looks for Android functions that don't exist yet on the oldest version we support. Lint misses
  them in our plain Kotlin modules. If you've read the code and it does check the version, add a line to
  [api-level-allowlist.txt](api-level-allowlist.txt).
- `release.py --verify` makes sure that a release contains no test code, a license for every library, and no more
  doors for other apps than [release-exported.txt](release-exported.txt) lists. It also builds
  [releases](../docs/RELEASE.md).

**Device tests** aren't part of `check.sh`. Some delete Autobahn's data, and they need to run in a certain order. The
header of [check.sh](check.sh) has every command. Don't use Gradle's `connectedDebugAndroidTest`: it uninstalls the
tests afterwards, and their results go with them.

## See the car's screen on your desktop

[headunit.py](headunit.py) opens the simulated car of a debug build in a window, and you can use it with the mouse.
How to set it up is in the [README](../README.md#developer-tools). It shows the display itself, not the video a car
would get.

## Requests by voice

[voice.py](voice.py) speaks to the assistant for you. The device's own speech engine says each sentence, the simulated
car passes it on as its microphone, and from there everything is real: recognizer, model and apps.

```sh
VOICE_BASE_URL=https://api.example.com VOICE_KEY=... \
  python3 tools/voice.py .scratch/voice/tasks.jsonl .scratch/voice/run1 --model MODEL
```

You need a debug build with App windows on and the microphone allowed. Each line of the file is a request:

```json
{"id": "site", "say": "Open example dot com in Chrome.", "answers": ["Yes."], "to": ["ALLOW_APP"]}
```

If the assistant asks something, it gets your `answers`, but only for the kinds of question in `to`. Any other
question gets "Cancel." `--pictures` also records the screen, for which you need `scrcpy` and `ffmpeg`. `--record`
keeps the details for the next tool.

**It really uses the apps on that device, with your accounts.** Pick requests that can't send, buy or delete anything.
It also changes the assistant's settings, so save `shared_prefs/autobahn_assistant.xml` first if you care about them.
Your key stays on the computer. Keep the results in `.scratch/`, since they hold whatever was said and shown.

## Reading a recording

With **Record what happens** on, the assistant writes down every step. [assistant_log.py](assistant_log.py) fetches
that from a debug build and prints it as a timeline:

```sh
python3 tools/assistant_log.py record on    # or switch it on in the settings
python3 tools/assistant_log.py pull
python3 tools/assistant_log.py show         # the newest one; --full for everything
python3 tools/assistant_log.py delete       # from this computer; --device for the device
```

`⏳` marks a wait of more than two seconds. Recordings have everything somebody said and saw. They land in
`.scratch/assistant-log/`, which Git ignores.

## Filming the interface

[ui.py](ui.py) plays through the app on an emulator and films it, so you can look at a movement before and after your
change.

```sh
python3 tools/ui.py run before .scratch/ui/before.apk apps interrupt --display wide phone --scale 1 5
python3 tools/ui.py run after .scratch/ui/after.apk apps interrupt --display wide phone --scale 1 5
python3 tools/ui.py compare before after
```

`--scale 5` slows all movement down five times. The last command prints the address of a page with both next to each
other. Besides `apps` and `interrupt` there are `sets`, `panels`, `settings`, `layout`, `divider` and `car`. Run
`divider` alone with `--display wide`, and `layout` last and not on `phone`. `car` needs `scrcpy`. All need `ffmpeg`
and an emulator image named `headfake`, or the name you give with `--avd`.

The setup opens Clock and Files and keeps the split before each journey that needs one.
For a fresh simulated car it declines access while locked.

It **deletes Autobahn's data** on that emulator, and refuses anything that isn't one. Do look at the pictures: a run
that passes only shows that the buttons were there. How smooth it is on a phone, an emulator can't tell you. The films
can show other people's apps, so keep them out of Git.

## Tests for the tools

`python3 -B tools/test_ui.py`, and the same for `test_headunit.py`, `test_voice.py`, `test_assistant_log.py` and
`test_release.py`. `secret-scan.py` and `api-level-check.py` have `--self-test`.
