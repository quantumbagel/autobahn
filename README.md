<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# ![Autobahn](docs/autobahn-wordmark.svg)

Autobahn is an open-source Android desktop for cars. Your apps run side by side in windows, such as a map next to your music, on your phone or tablet and on your car's display. One narrow edge keeps the time, the next
turn, what's playing and your apps within reach. If you like, an assistant helps by voice.

> [!WARNING]
> Autobahn is in pre-alpha. Expect things to change or break. It has run on one tablet, with a simulated car. **No phone and no real car has been tried.** [STATUS.md](STATUS.md) says what works and what nobody has seen yet.

**New here?** [What you need](#what-you-need) · [Install it](#install-it) · [Try it](#try-it) · [The assistant](#the-assistant-optional) · [In a car](#in-a-car) · [Work on the code](#modules)

## What you need

- **An Android 12 phone or tablet, or later.** Only Android 17 has been tried. The APK also installs on Android 10 and 11, but you can't get past App windows setup there.
- **[Shizuku](https://shizuku.rikka.app) or a computer with `adb`,** for [App windows](#app-windows-required). Without it Autobahn can't show other apps.
- **The APK.** Take it from [Releases](https://github.com/quantumbagel/autobahn/releases), or [build it](#build-and-test).
- For the assistant, a key from an AI provider. For a car, a certificate it accepts, which Autobahn doesn't include.

You don't need an account, a car or a key to try the rest.

## Install it

1. **Install the APK.** Open it on your phone and allow your browser or file manager to install apps when Android asks. Or, with a computer: `adb install -r autobahn-<version>.apk`.
2. **[Turn on App windows](#app-windows-required).** Autobahn starts with that page.
3. **Choose where you'll use it.** Take **This device** to try it without a car. Home opens with your apps.

None of this needs an account, and with a computer it doesn't need a network either.

**If Android blocks a setting,** such as access to notifications or accessibility, that's because the APK didn't come from a store. In Android's App info for Autobahn, tap the three dots
at the top, then **Allow restricted settings**. They only show up after you've tried the setting once.

**To update,** install the newer APK over the old one. Your layouts, settings, reminders and key stay. App windows stops, so [turn it on again](#app-windows-required).

## Try it

- **Open apps.** Tap the grid at the end of the edge, then an app. It opens beside what's there. Tap the grid again to go back.
- **Arrange.** Drag the line between two windows, or throw it. Push a window into the edge to put it away, and pull the line at the edge to
  bring it back. Tap a line to see every size.
- **Use sets.** Windows that stand together are a set. In Apps, tap **New set**, then an app. Tap the small icons on the edge to go to the last
  set and back, or swipe along the edge. In Apps, hold an app and drag it onto a set to put it there.
- **Pull things out.** A place on the edge with a short line beside it, like a message or the next turn, can be pulled out as a window.
- **Answer an app's questions.** When an app asks for a permission, its window can't take the answer. Tap **Open on phone**, answer there, come back and tap **Try again**.
- **Save.** Settings (Apps → Autobahn) → Dashboard → Layouts keeps a set under a name.
- **Move to a new phone.** Android can copy your layouts, places, timers and lists when you set up a new phone from your old
  one. The certificate, keys, permissions and automations [stay behind](docs/PRIVACY_AND_SECURITY.md#moving-to-a-new-phone).

Autobahn doesn't block apps, video or typing while you drive. You're responsible for using it safely and legally.
See [how Autobahn uses driving state](docs/PRIVACY_AND_SECURITY.md#driving-state-in-plain-language).

### App windows (required)

App windows runs your other installed apps inside Autobahn. It uses a companion process with the privileges of the
`adb shell` user. Read [what that means](docs/PRIVACY_AND_SECURITY.md#app-windows-mode-trust-model-and-how-to-turn-it-off)
before you start.

You can't skip setup. Start the companion in one of two ways. Once it connects, Autobahn takes you to the first setup question or straight to Home.

- **With Shizuku,** on the phone alone. Install and start [Shizuku](https://shizuku.rikka.app), then follow the page in Autobahn.
- **With a computer** that has [`adb`](https://developer.android.com/tools/releases/platform-tools). On the phone, turn on Developer options and USB debugging
  (**Use a computer instead** says how), connect it by USB and allow the computer. Then run this on the computer:

  ```sh
  adb shell 'CLASSPATH=$(pm path dev.quantumbagel.autobahn | cut -d: -f2) app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain'
  ```

  When it says `connected`, you can unplug the cable. Run it again after every restart of the phone and every update of Autobahn. In Windows' Command Prompt, type the command that Autobahn shows instead.

With Shizuku running, Autobahn starts the companion again when you open it, for example after an
update. After a reboot, start Shizuku first. If you tap **Turn off**, it stays off until you
[start it yourself](windows/README.md#turning-it-on). A connected car display will ask you to finish setup
on the phone.

## The assistant (optional)

Press Talk and say what you want, in your own words. To type instead, pull Talk out of the edge. For example:

- "Put Music next to Maps." "Open a series and play season 2, episode 2."
- "Play some jazz." "Find a gas station near me." "Take me home." "How long until we arrive?"
- "Read my messages." "Reply that I'm ten minutes late." "Call Sam."
- "Set a timer for ten minutes." "Remind me to buy milk when I park." "What's next today?"
- "Will it rain tonight?" "Who won the game last night?" "Open Music whenever I park."

**What can I say?** in Talk has all of it, with what isn't set up yet. It asks before it sends, calls, buys or deletes something, and **When to ask** lets you change that. In this early version it doesn't ask about buttons inside apps that it doesn't know.
Not all of this has been tried for real. [STATUS.md](STATUS.md#what-the-assistant-does) says which parts.

**What it needs.** It's off until you set it up in Settings → Assistant: choose an AI provider (Claude, OpenAI, Gemini, OpenRouter or a server of your own), and enter a key from their website. The setup shows how to get one and what each one costs. Not sure? In [our tests](docs/TESTED.md) Claude Sonnet made the fewest mistakes, for about 1 cent a request. Claude Haiku costs less than a tenth of a cent and is a little quicker, but acts on misheard words more often.
Android asks for each thing it uses, such as the microphone or your calendar. **Ready for the car** has them in one place, so nothing asks for your phone while you drive.

**What goes where**

- **Your provider** gets your words as text, what you had the assistant remember, the names of your open apps, and what it finds for you, such as messages or places. If it uses an app for you, it also gets what that app shows, as text or as a
  picture. You can keep [each kind of private data](docs/PRIVACY_AND_SECURITY.md#private-data-by-kind) on your phone, and turn off the screen of each app. The coordinates of where you are never go there.
- **The sound of your voice** goes to Android's speech recognition. It stays on your phone if that can do it there. Otherwise the speech service on your phone may use its own servers. Autobahn sends no sound to the internet.
- **Search, map and weather services** get what you look for, or roughly where you are, only when you ask for something that needs it.
- **Kept on your phone:** your key, encrypted. Conversations aren't kept, unless you turn on **Record what happens**.

[Privacy and security](docs/PRIVACY_AND_SECURITY.md) has all of it, and [assistant-android/README.md](assistant-android/README.md) has setup, voice and limits.

## In a car

Projection requires a certificate and key that your car accepts. Autobahn doesn't include them. You can generate a
pair on the phone, but a production car may reject it.

With the car parked and your phone unlocked, follow [an hour with a car](docs/DEVICE_CHECKS.md#an-hour-with-a-car). There are more details for [USB](docs/DEVICE_CHECKS.md#car-over-usb) and
[wireless](docs/DEVICE_CHECKS.md#car-over-wireless). Wireless projection never starts automatically.

## Prerequisites

To build Autobahn:

- JDK 17 or newer.
- Android SDK platform 37 (`android-37.0`) and build-tools `37.0.0`. Point `ANDROID_HOME` or `sdk.dir` in
  `local.properties` to your SDK.
- Python 3 for the scripts in `tools/`, and `adb` to install the APK.

The first build needs network access. Once Gradle has cached the dependencies, you can build with `--offline`.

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

## Developer tools

In a debug build, open **Settings → About → Developer tools**:

- **Simulated drive** starts parked, drives, stops at a light, parks again and disconnects. Automations don't run during it
  unless you turn that on.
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
- [STATUS.md](STATUS.md): what works, how we know, what nobody has seen yet, release blockers and known defects
- [What's been tested](docs/TESTED.md), with numbers and records, and [checks to run on a real device](docs/DEVICE_CHECKS.md)
- [CHANGELOG.md](CHANGELOG.md): what changed in each version
- [ROADMAP.md](ROADMAP.md): what comes next
- [SECURITY.md](SECURITY.md): how to report a security problem
- [CONTRIBUTING.md](CONTRIBUTING.md): rules for code, commits, versions and evidence
- [AGENTS.md](AGENTS.md): guidance for coding agents on preserving coverage and avoiding redundant tests
- [Architecture](docs/ARCHITECTURE.md) and [design](docs/DESIGN.md)
- Adding [an assistant tool](assistant/README.md#adding-a-tool) or [a car reading](vehicle/README.md#adding-a-signal)
- [Privacy and security](docs/PRIVACY_AND_SECURITY.md) and [app compatibility](docs/COMPATIBILITY.md)
- [Making a release](docs/RELEASE.md)
- [Evidence](docs/evidence/): the recorded runs
- Protocol provenance: [link](link/PROVENANCE.md) and [car](car/PROVENANCE.md)

## License

Autobahn is free software: you can redistribute it and/or modify it under the terms of the GNU General Public License as
published by the Free Software Foundation, either version 3 of the License, or (at your option) any later version. It comes
without any warranty; see [LICENSE](LICENSE).

The Gradle wrapper stays under Apache-2.0; other dependencies are in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The app shows all licenses under Settings → About → Licenses.

The car-link protocol code was written for Autobahn. Its IDs and field numbers come from `f1xpl/aasdk`,
`opencardev/aasdk`, `opencardev/openauto`, `gartnera/headunit` and Google's Desktop Head Unit enum tables. See
[link/PROVENANCE.md](link/PROVENANCE.md) for details and what isn't cleared yet, and [car/PROVENANCE.md](car/PROVENANCE.md) for the wireless
service UUID.
