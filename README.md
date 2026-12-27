<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# ![Autobahn](docs/autobahn-wordmark.svg)

Autobahn is an open-source Android desktop for car screens. You can put maps next to music, resize the windows and save
the layout. A rail keeps shortcuts, status, Back and Home in reach. The same APK runs on a phone or tablet and supports
projection to a car display.

**Pre-alpha.** We've tested app windows and parts of the assistant on one Samsung tablet. So far we've only tested USB
and wireless projection with a simulated head unit. We haven't tested on a physical phone or in a car. See
[status and release blockers](STATUS.md) and [project decisions](DECISIONS.md).

## Prerequisites

- JDK 17 or newer.
- Android SDK platform 37 (`android-37.0`) and build-tools `37.0.0`. Set `ANDROID_HOME`, or `sdk.dir` in `local.properties`.
- Python 3 for the checks in `tools/`, and `adb` to install a build.

The first build needs network access. Once the Gradle cache is full, `--offline` works.

Autobahn requires App windows, which needs Android 12 or later and has only run on Android 17. The APK also installs on
Android 10 (API 29) and 11, but you can't get past App windows setup there.

## Build and test

```sh
./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :core:test             # one JVM module
./gradlew :app:testDebugUnitTest # one Android module's unit tests, no device needed
tools/check.sh                   # everything: tests, lint, builds, release contents, secret scan
tools/check.sh --offline         # the same, from the local Gradle cache
```

`tools/check.sh` doesn't run the instrumented tests. Some of them replace layouts or credentials, so read the header of
[`tools/check.sh`](tools/check.sh) before running any on a device you use. Release builds are unsigned;
[docs/RELEASE.md](docs/RELEASE.md) covers signing.

## Try it

You don't need a car, an account or a key. [Turn on App windows](#app-windows-required) first, then choose **This device**.

- **Get around.** The grid at the end of the rail opens Apps; tap it again to return. With the assistant on, hold the grid
  for Talk. If there's room next to Back, Overview appears there, with Talk in the first slot when it's enabled. Back goes
  up one level; Close dismisses the whole panel. Tap the clock or bell for Control Center.
- **Choose an app.** Tap an app to choose where it goes or open it in a temporary window. On a roomy local tablet, you can
  also drag an icon sideways onto a window to place it, or onto the rail to pin it. With 16 or more apps, you can search by
  name or package while parked or off-trip. For other ways to open an app, tap **App options** and then the app, or hold its icon.
- **Arrange.** Drag a divider to resize, double-tap it to balance, or tap it for steps. Drag the small handle at the top of a
  hosted app to swap or dock it without entering Edit layout. Tap the handle for controls, or double-tap it to expand and
  restore. Apps → Overview → **Edit layout** moves any window.
- **Save.** Done leaves editing. In Overview, **Update layout** changes a saved layout, **Save as new** keeps a separate copy,
  and **Discard changes** restores the saved one.
- **Back up.** Settings → Backup & restore exports layouts, automations, places and settings, without keys or credentials.
  Imported automations need your approval before they run.

Autobahn doesn't block apps, video or typing while you drive. Using it safely and legally is up to the driver
([details](docs/PRIVACY_AND_SECURITY.md#driving-state-in-plain-language)).

### App windows (required)

App windows runs your other installed apps inside Autobahn. It uses a companion process with the rights of the adb shell
user, so read [what that means](docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off) first.

Setup is the first screen, and you can't skip it. Start the companion with [Shizuku](https://shizuku.rikka.app) on the
device, or choose **Use a computer instead** to get the exact command. Once it connects, you go on to the first question or
Home.

Autobahn never starts the companion by itself. After a reboot, an update, Turn off or a lost connection, setup comes back on
the phone and a connected car display tells you to finish there. More in
[windows/README.md](windows/README.md#turning-it-on).

### Assistant (optional)

The assistant is off until you choose a provider and enter your own key under Settings → Assistant. Requests can cost money.
See [assistant-android/README.md](assistant-android/README.md) for setup, voice modes and limits.

### A real car (unverified)

Projection needs a certificate and key the car accepts. Autobahn doesn't include them, and a production car may refuse a
pair you make yourself. Only try it parked, with the phone unlocked: follow the
[USB steps](car/README.md#first-parked-car-test-in-order) or the
[wireless steps](car/README.md#parked-2026-accord-wireless-check). Wireless never starts by itself.

## Developer tools

In a debug build, open **Settings → Health → Developer tools**:

- **Simulated drive** plays parked, driving, a stop at a light, parked and disconnected. Automations only dry-run unless you
  turn that off.
- **Simulated head unit** runs the real car session, encoder and touch input inside the app. **Connect without touch** acts
  like a car with a knob.
- **Check signal only**, **Send to car for 20 s** and **Car scroll timing** measure audio and scrolling with a parked car. No
  audio is saved. Don't use Talk during the audio test.

**Head-unit viewer.** Shows the simulated car display in a desktop window. Needs `adb`, `scrcpy` and Python with Tk, and an
unlocked device that has finished setup:

```sh
./gradlew :app:assembleDebug
python3 tools/headunit.py --install   # first run or update; ends App windows, so turn it on again
python3 tools/headunit.py             # later runs; --help lists profiles, frame rates and --serial
python3 -B tools/test_headunit.py     # its own tests, no device
```

You're seeing the car display mirrored by scrcpy, not the decoded car stream, and mouse input bypasses the receiver's touch
path.

**Assistant benchmark.** `./gradlew :assistant:benchmark` uses scripted model moves, so it measures Autobahn, not a model.

## Modules

| Module                                              | What it owns                                                             |
| --------------------------------------------------- | ------------------------------------------------------------------------ |
| [`:app`](app/README.md)                             | Home, the one dashboard renderer, settings, and the glue between modules |
| [`:core`](core/README.md)                           | Screen document, layout solver, the one edit path, stores                |
| [`:vehicle`](vehicle/README.md)                     | Car signals, Park detection, automations, replay                         |
| [`:link`](link/README.md)                           | Car-link protocol, identity validation, session                          |
| [`:car`](car/README.md)                             | USB and wireless, video, input, audio, identity vault                    |
| [`:headunit-sim`](headunit-sim/README.md)           | Simulated head unit, for debug builds and tests                          |
| [`:assistant`](assistant/README.md)                 | Conversation, tools, checks before actions, benchmark                    |
| [`:assistant-android`](assistant-android/README.md) | Providers, speech, credentials, Talk and its settings                    |
| [`:windows`](windows/README.md)                     | App windows and its companion                                            |
| `:probe`, `:labs`                                   | Test app and window experiments ([results](docs/COMPATIBILITY.md))       |

## Documents

- [DECISIONS.md](DECISIONS.md): what we decided and why, plus [open questions](DECISIONS.md#open-questions)
- [STATUS.md](STATUS.md): what has been tested, release blockers, acceptance tests and next checks
- [CHANGELOG.md](CHANGELOG.md): what changed in each version
- [CONTRIBUTING.md](CONTRIBUTING.md): rules for code, commits, versions and evidence
- [Architecture](docs/ARCHITECTURE.md), [design](docs/DESIGN.md) and [extending Autobahn](docs/EXTENDING.md)
- [Privacy and security](docs/PRIVACY_AND_SECURITY.md) and [app compatibility](docs/COMPATIBILITY.md)
- [Assistant request counts](docs/ASSISTANT_EFFICIENCY.md) and [making a release](docs/RELEASE.md)
- [Evidence](docs/evidence/): the recorded runs
- Protocol provenance: [link](link/PROVENANCE.md) and [car](car/PROVENANCE.md)

## License

Autobahn is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as
published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. It comes
without any warranty; see [LICENSE](LICENSE).

The Gradle wrapper stays under Apache-2.0; other dependencies are in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

The car-link protocol code was written for Autobahn. Its ids and field numbers come from f1xpl/aasdk, opencardev/aasdk,
opencardev/openauto, gartnera/headunit and Google's Desktop Head Unit enum tables. See
[link/PROVENANCE.md](link/PROVENANCE.md) for the details and [car/PROVENANCE.md](car/PROVENANCE.md) for the wireless
service UUID.
