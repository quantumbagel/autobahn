<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# How the code fits together

Read this before your first change. It tells you which module owns what, and the few paths that everything goes
through. Each module's README has the details, and [DECISIONS.md](../DECISIONS.md) has the reasons.

## Modules

| Module | What's in it |
| --- | --- |
| [`:app`](../app/README.md) | Home, the one renderer for phone and car, settings, and the glue between the others |
| [`:core`](../core/README.md) | Windows and sets, the layout solver, the one way to change them, and their files. Plain Kotlin |
| [`:vehicle`](../vehicle/README.md) | What the car reports, when it counts as parked, and automations. Plain Kotlin |
| [`:link`](../link/README.md) | The protocol between phone and car, and checking certificates. Plain Kotlin |
| [`:car`](../car/README.md) | The Android side of a car session: USB, wireless, video, touch, sound, and the stored certificate |
| [`:assistant`](../assistant/README.md) | The conversation, its tools, when it asks, memory and the benchmark. Plain Kotlin |
| [`:assistant-android`](../assistant-android/README.md) | Speech, AI providers, stored keys, Talk and its settings |
| [`:windows`](../windows/README.md) | App windows and the helper behind it, which the code calls the companion |
| [`:headunit-sim`](../headunit-sim/README.md) | A simulated car for debug builds and tests. Plain Kotlin |
| [`:probe`](../probe/README.md) | A small separate app for device tests |

Outside the modules, [`tools/`](../tools/README.md) has the scripts and [`gradle/`](../gradle/README.md) the versions
of everything we build with.

## Modules and dependencies

Dashed lines are only there in debug builds or tests.

```mermaid
graph TD
    app[":app"] --> core[":core"]
    app --> vehicle[":vehicle"]
    app --> link[":link"]
    app --> car[":car"]
    app --> assistantAndroid[":assistant-android"]
    app --> windows[":windows"]
    app -.->|debug builds and device tests| sim[":headunit-sim"]
    car --> link
    car -.->|debug bench and device tests| sim
    sim --> link
    sim -.->|tests only| core
    assistant[":assistant"] --> core
    assistant --> vehicle
    assistantAndroid --> assistant
    probe[":probe"]
```

The plain Kotlin modules have no Android on their classpath, so importing an Android class there doesn't compile. Only
`:app` sees everyone, so that's where most adapters are: `carlink/` passes car data on, `talk/` gives the assistant
what it needs, `panes/` connects windows to App windows, and `banners/` handles notifications and calls.

Each feature has one owner, and the others use its API. If you're about to copy a rule into a second module, look for
its owner first.

## The edit path

The phone and each car have their own sets and their own `ScreenEditor`. A finger, the assistant and an automation all
change windows the same way: they hand an `EditRequest` to `ScreenEditor.submit`. It goes through these steps and
stops at the first one that fails, with a reason:

1. Plan the change on the current windows.
2. Check that this phone can show what's being added.
3. Check that the result fits the display.
4. Check that nothing else has changed meanwhile. Two edits are never merged.
5. Save it.
6. Report what happened to each window.

Undo uses the same path and goes back up to 20 steps. A request that's sent twice runs once.

Phone and car draw with the same `DashboardSurface`, and every rectangle comes from `LayoutSolver`. Touches are
matched against the same solver, so don't add a second way to draw or to find what was touched.

## The car session

`:link` speaks the protocol and `:car` does the Android part. In tests and debug builds, `:headunit-sim` plays the
car. Every message gets a time from `SystemClock.elapsedRealtime()` when it arrives, and the code that decides about
parking uses the same clock.

The phone doesn't check who the car is. It accepts any certificate, so the car's readings are only as trustworthy as
the cable or the wireless device you chose. `:app` decides which car may be used while the phone is locked.

[car/README.md](../car/README.md) goes through a session from the cable to the first tap, and
[link/README.md](../link/README.md#diagnosis-codes) lists the codes for what can go wrong.

## App windows

The companion is a process that somebody starts from Autobahn's own APK, and it runs as the adb shell user. For each
window it makes a virtual display, starts the app there, draws it into the window and passes touches on. It only
answers Autobahn, and it decides by itself what it opens.

Home waits until it's connected. [windows/README.md](../windows/README.md) has the interface and the states of a
window.

## Driving

`:vehicle` decides between `VerifiedPark`, `OffTrip`, `Driving` and `Unknown`. Automations and the Car page use that.
It never stops something that a person asks for, so don't ask it before an edit, a touch or a tool.

## What's only in debug builds

The simulated car, the Developer tools page, the car bench in `:car`, and the fakes and benchmark of `:assistant`.
`tools/release.py` checks that none of it is in a release. The one certificate generator that ships is
`SelfMadeIdentity` in `:link`, which makes the certificate under **Create one on this phone**.
