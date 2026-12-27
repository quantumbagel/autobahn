<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# ![Autobahn](docs/autobahn-wordmark.svg)

Autobahn is an open-source Android desktop for cars. You can open maps next to music, resize the windows and save your
setup. A rail keeps shortcuts, status indicators, Back and Home within easy reach. The same APK runs on your phone or
tablet and supports projection to a car display.

> [!WARNING]
> Autobahn is in pre-alpha. Expect things to change or break. Projection has been tested with a simulated car, not a
> real one. See [what has been tested](docs/TESTED.md) for details.

## Prerequisites

- JDK 17 or newer.
- Android SDK platform 37 (`android-37.0`) and build-tools `37.0.0`. Point `ANDROID_HOME` or `sdk.dir` in
  `local.properties` to your SDK.
- Python 3 for the scripts in `tools/`, and `adb` to install the APK.

The first build needs network access. Once Gradle has cached the dependencies, you can build with `--offline`.

You'll need **Android 12 or later** to use App windows, the feature that lets Autobahn show your installed apps. The
APK also installs on Android 10 (API 29) and 11, but you can't get past App windows setup on those versions.

## Build and test

```sh
./gradlew :app:assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
./gradlew :core:test             # one JVM module
./gradlew :app:testDebugUnitTest # one Android module's unit tests, no device needed
tools/check.sh                   # everything: tests, lint, builds, release contents, secret scan
tools/check.sh --offline         # the same, from the local Gradle cache
```

`tools/check.sh` doesn't run instrumented tests. Some of those tests replace layouts or credentials. Read the
[device test instructions](tools/check.sh) before running them on a device you rely on.

Release builds are unsigned. See [the release guide](docs/RELEASE.md) for signing instructions.

## Try it

You don't need a car, an account or a key. [Turn on App windows](#app-windows-required) first, then choose **This device**.

- **Get around.** Tap the grid at the end of the rail to open or close Apps. If the assistant is on, hold the grid for
  Talk. When there's room, the rail also shows Overview next to Back and a shortcut for Talk if enabled. Back takes you
  up one level. Close dismisses the whole panel. Tap the clock or bell to open Control Center.
- **Pick an app.** Tap an app to choose where to put it or open it in a temporary window. On a tablet with enough space,
  you can drag an icon sideways onto a window to open it there, or onto the rail to pin it. With 16 or more apps, you can
  search by name or package while parked or off-trip. For more options, hold the icon or tap **App options**, then the app.
- **Arrange.** Drag a divider to resize the windows, double-tap to make them equal or tap to resize in steps. Drag the
  handle at the top of a hosted app to swap or dock it. Tap the handle for controls, or double-tap to expand the app
  and again to restore it. To move any window, go to Apps → Overview → **Edit layout**.
- **Save.** Tap **Done** to leave the editor. In Overview, choose **Update layout** to change the saved layout,
  **Save as new** to keep a separate copy or **Discard changes** to restore the saved version.
- **Back up.** Settings → Backup & restore lets you export layouts, automations, places and other settings without
  your keys or credentials. Imported automations need your approval before they run.

Autobahn doesn't block apps, video or typing while you drive. You're responsible for using it safely and legally.
See [how Autobahn uses driving state](docs/PRIVACY_AND_SECURITY.md#driving-state-in-plain-language).

### App windows (required)

App windows runs your other installed apps inside Autobahn. It uses a companion process with the privileges of the
`adb shell` user. Read [what that means](docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off)
before you start.

You can't skip setup. Start the companion on your device with [Shizuku](https://shizuku.rikka.app), or choose
**Use a computer instead** to see the exact command. Once the companion connects, Autobahn takes you to the first
setup question or straight to Home.

Autobahn never starts the companion on its own. If you reboot, update Autobahn, tap **Turn off** or lose the connection,
you'll need to [start it again](windows/README.md#turning-it-on). A connected car display will ask you to finish setup
on the phone.

### Assistant (optional)

The assistant is off by default. To turn it on, pick a provider and enter your own key in Settings → Assistant.
Your provider may charge for requests.
See [assistant-android/README.md](assistant-android/README.md) for setup, voice modes and limits.

### In a car

Projection requires a certificate and key that your car accepts. Autobahn doesn't include them. You can generate a
pair on the phone, but a production car may reject it.

With the car parked and your phone unlocked, follow the [USB instructions](docs/DEVICE_CHECKS.md#car-over-usb) or the
[wireless instructions](docs/DEVICE_CHECKS.md#car-over-wireless). Wireless projection never starts automatically.

## Developer tools

In a debug build, open **Settings → Health → Developer tools**:

- **Simulated drive** starts parked, drives, stops at a light, parks again and disconnects. By default, you'll see what
  automations would do without actually running them.
- **Simulated head unit** runs the real projection session, encoder and touch input inside the app. Choose **Connect
  without touch** to simulate a car with a knob instead of a touchscreen.
- **Check signal only** and **Send to car for 20 s** test audio without saving a recording. Don't use Talk during the
  audio test. **Car scroll timing** measures touch and video timing. Run these checks only while parked.

**Head-unit viewer.** To see the simulated car display in a desktop window, you'll need `adb`, `scrcpy`, Python with Tk
and an unlocked device that has finished setup:

```sh
./gradlew :app:assembleDebug
python3 tools/headunit.py --install   # first run or update; ends App windows, so turn it on again
python3 tools/headunit.py             # later runs; --help lists profiles, frame rates and --serial
python3 -B tools/test_headunit.py     # its own tests, no device
```

The viewer mirrors the simulated display with `scrcpy`. It doesn't decode the car stream, and mouse input bypasses
the receiver's touch handling.

**Assistant benchmark.** Run `./gradlew :assistant:benchmark` to measure Autobahn's performance with scripted model
responses. It doesn't measure the model itself.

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
| [`:probe`](probe/README.md)                         | Separate test app with observable windows, media and notifications       |
| [`:labs`](labs/README.md)                           | Window-hosting experiments using the probe, not the product runtime      |

## Repository layout

Each module has its own `build.gradle.kts` file and `src/` tree. See its README for a package map. The root
[settings file](settings.gradle.kts) lists the modules and repositories; the [root build](build.gradle.kts) declares
shared plugins. See [Architecture](docs/ARCHITECTURE.md#modules-and-dependencies) for the dependency graph.

| Under a module's `src/` | What belongs there, when present                                                                                              |
| ----------------------- | ----------------------------------------------------------------------------------------------------------------------------- |
| `main/`                 | Kotlin sources under `kotlin/dev/quantumbagel/autobahn/`; Android modules also have a manifest and may have `res/` or `aidl/` |
| `debug/`, `release/`    | Code, manifest entries and resources specific to that build variant                                                           |
| `test/`, `testDebug/`   | Local JVM tests and their resources; `testDebug/` can use debug-only code                                                     |
| `testFixtures/`         | Reusable test helpers, separate from production code                                                                          |
| `androidTest/`          | Tests that run on a device or emulator, separate from the local checks                                                        |

Outside the modules:

- [`.github/workflows/`](.github/workflows/README.md) runs the checks on GitHub.
- [`gradle/`](gradle/README.md) pins the build tool, plugins and libraries.
- [`tools/`](tools/README.md) contains the checks, release scripts and head-unit viewer.
- [`docs/`](docs/README.md) holds design and operations guides and the [evidence archive](docs/evidence/README.md).

`build/`, `.gradle/` and `.kotlin/` are generated locally. Put temporary logs and drafts in `.scratch/`.

## Documents

- [DECISIONS.md](DECISIONS.md): what we decided and why, plus [open questions](DECISIONS.md#open-questions)
- [What's been tested](docs/TESTED.md) so far and what [checks you should run on a real device](docs/DEVICE_CHECKS.md).
- [STATUS.md](STATUS.md): release blockers, known defects and acceptance tests
- [CHANGELOG.md](CHANGELOG.md): what changed in each version
- [CONTRIBUTING.md](CONTRIBUTING.md): rules for code, commits, versions and evidence
- [AGENTS.md](AGENTS.md): guidance for coding agents on preserving coverage and avoiding redundant tests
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

The car-link protocol code was written for Autobahn. Its IDs and field numbers come from `f1xpl/aasdk`,
`opencardev/aasdk`, `opencardev/openauto`, `gartnera/headunit` and Google's Desktop Head Unit enum tables. See
[link/PROVENANCE.md](link/PROVENANCE.md) for details and [car/PROVENANCE.md](car/PROVENANCE.md) for the wireless
service UUID.
