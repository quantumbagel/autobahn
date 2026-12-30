<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Compatibility: which apps can Autobahn host?

With [App windows](#with-app-windows-on) on, Autobahn opens other installed apps in its own panes. Amazon Music, Moonfin and
Google Maps have opened, resized and run side by side on a Samsung Galaxy Tab S11. On an emulator, Android's Clock and the
probe (our own test app) have run side by side and taken taps.

Without it, Android doesn't let an app put another app's window inside its own. That's why Autobahn
[requires App windows](../DECISIONS.md#app-windows). [What Android blocks](#what-android-blocks) has the details.

In the tables, "Works" names the device we saw it on, "Blocked by Android" means an ordinary app is refused or can't get the
permission, and "Not tried" means nobody has checked. No phone has been tried. [TESTED.md](TESTED.md) lists the devices and
the results for the rest of Autobahn.

## With App windows on

You start a small companion from Autobahn's own APK, either with Shizuku on the phone or with one `adb` command from a
computer. You have to start it again after every reboot and every Autobahn update. It runs as the adb shell user, which is
allowed to do what an ordinary app isn't: it gives each pane its own display, starts the app there, forwards touch and keeps
the keyboard in the pane. It needs Android 12 or later. [windows/README.md](../windows/README.md) explains how it works and
[which apps it refuses to open](../windows/README.md#what-the-companion-opens), such as Android's settings.

| App | Open | Beside another app | Resize | Tap | Type | Evidence |
| --- | --- | --- | --- | --- | --- | --- |
| Amazon Music (`com.amazon.mp3`) | Works (tablet) | Works (tablet) | Works (tablet) | Not tried | Not tried | [Tablet][T] |
| Moonfin (`org.moonfin.androidtv`) | Works (tablet) | Works (tablet) | Works (tablet) | Not tried | Not tried | [Tablet][T] |
| Google Maps | Works (tablet) | Works (tablet) | Works (tablet) | Not tried | Not tried | [Tablet][T] |
| Clock (AOSP, `com.android.deskclock`) | Works (emulator) | Works (emulator) | Not tried | Works (emulator) | Not tried | [Emulator][W] |
| Probe (ours) | Works (tablet, emulator) | Works (tablet, emulator) | Works (emulator) | Works (emulator) | Works (tablet, emulator) | [Tablet][L], [emulator][W] |

Amazon Music, Moonfin and Google Maps, on the tablet:

- Nobody tapped, typed, pressed Back or played anything in them.
- Each opened 3 out of 3 times. The first picture took a median of 289 ms for Amazon Music, 445 ms for Moonfin and 240 ms for
  Google Maps.
- They ran in pairs, in both orders, and beside the probe. They were resized to 480 × 480, 480 × 478 and 400 × 360 dp and
  back, and to full screen, without restarting.
- Amazon Music kept running when its window was closed and reopened. Moonfin and Google Maps came back in a new process. We
  didn't compare what you'd see on screen afterwards.
- Each moved to two simulated car displays and back without restarting.

Other results:

- **Samsung Calculator and Clock.** Gemini arranged them beside the probe on the tablet from typed requests, and typed into
  the probe ([evidence][L]). The assistant hasn't typed into any other app.
- **Clock.** On the emulator, a tap opened Clock's notification settings. The pane reported that another app was on top, and
  Back returned to Clock. The probe beside it didn't get the tap.
- **Touch and typing in the probe.** On the emulator, taps landed on the exact pixel, including through a stand-in for the car
  display. Its text field opened the keyboard inside the pane, and text sent as key events arrived.
- **Sound.** The probe's tone was routed to the phone's own speaker, not through Autobahn (emulator). No other app's sound has
  been tried in a window.
- **Locked phone.** The probe stopped drawing and taking input while the phone was locked, on the phone and on a stand-in for
  the car display ([emulator](evidence/windows/emulator-api37-20261219-hardening/README.md)). With
  [the switch for it](PRIVACY_AND_SECURITY.md#apps-in-the-car-while-your-phone-is-locked) on, the probe, Clock and Files stayed live in the
  simulated car, with the phone's screen on and off ([emulator](evidence/windows/emulator-api37-20261230-locked/README.md)).
- **Secure apps.** Not tried. An app can mark a window secure, as banking apps do, and the companion lacks the permission to
  capture those, so we expect them to be black. Autobahn reads the mark and says "This app can't be shown in a window", with
  **Open on phone** on the phone and **Close** in the car.

## Without App windows

This is what an ordinary Android app can do. We tried it with Clock and the probe on one Android 17 emulator
([evidence](evidence/windows/emulator-api37-20261217/README.md)). Amazon Music, Moonfin and a map app weren't installed there.
Android refused our own activities the same way it refused Clock, so we expect it to refuse those apps too.

| With another app, an ordinary app can… | On the phone's screen | In the car picture |
| --- | --- | --- |
| Open it | Works (emulator) | Blocked by Android |
| Show it beside Autobahn | Works (emulator), as Android's split screen | Blocked by Android |
| Choose its size and position | Blocked by Android | Blocked by Android |
| Send it taps or text | Blocked by Android | Blocked by Android |
| Read or control its media session | Blocked by Android until you allow notification access | Same |
| Browse and search its media library | Works (emulator), probe only | Same |

In split screen, you touch the other app directly, as usual. We didn't try that with Clock.

### What Android blocks

The errors are what the emulator returned. The permissions come from reading Android's source and documentation. Names like
`E2/clock/private` are experiments in [`labs-instrumented.json`][labs].

| Blocked | What it would take | What happened |
| --- | --- | --- |
| Opening any activity, even our own, on a virtual display we created | `INTERNAL_SYSTEM_WINDOW` (signature\|module\|recents). Or the target sets `android:allowEmbedded="true"` and the caller has `ACTIVITY_EMBEDDING` (signature\|privileged) or an activity already on that display | `SecurityException: Permission Denial: starting Intent { … cmp=com.android.deskclock/.DeskClock } … with launchDisplayId=N` (`E2/clock/private`, `E2/own-display-presence`) |
| Sending touch or keys to another app's window | `INJECT_EVENTS` (signature) | `SecurityException: Injecting input events requires the caller (or the source of the instrumentation, if any) to have the INJECT_EVENTS permission.` (`E2c/ordinary-process-sendPointerSync`) |
| Creating a trusted, mirroring or secure virtual display | `ADD_TRUSTED_DISPLAY` (signature\|role); `ADD_MIRROR_DISPLAY` (internal\|role) or `CAPTURE_VIDEO_OUTPUT` (signature); `CAPTURE_SECURE_VIDEO_OUTPUT` | `SecurityException: Requires ADD_TRUSTED_DISPLAY permission to create a trusted virtual display.` The other kinds fail with similar errors (`E2e`) |
| Resizing or placing another app's window | `MANAGE_ACTIVITY_TASKS` (signature\|recents) | No error. We asked for 600 × 600 with `setLaunchBounds` and got 634 × 530 (`E4/probe-plain`) |
| Opening the keyboard in a cooperating app's pane | `INTERNAL_SYSTEM_WINDOW` and `MANAGE_ACTIVITY_TASKS`, to control the display's keyboard and focus | No error. The text field gets focus but no keyboard (`E2d-keyboard`, `E2c-scvh/direct-default-display`) |
| Reading another app's media session | `MEDIA_CONTENT_CONTROL` (signature\|privileged), or notification access | `SecurityException: Missing permission to control media.` (`E3b`) |
| Using Android's projection and app streaming roles | `SYSTEM_AUTOMOTIVE_PROJECTION` or `COMPANION_DEVICE_APP_STREAMING`, which only system apps can hold | The roles exist, but we don't hold them (`E7`) |

A car certificate and key don't help with any of this. They identify Autobahn to a head unit and grant no Android permission.

### What an ordinary app can show instead

None of these replaces a real app window:

- **Something Autobahn draws itself**, on its own surface or on a virtual display for the car. Works (emulator).
- **An app that cooperates.** It draws into a `SurfaceControlViewHost` that Autobahn places in a pane. With the probe,
  drawing, resizing and touch work (emulator), but the keyboard doesn't.
- **App widgets**, once you approve each one in Android's dialog. Showing and tapping one hasn't been tried.
- **Android's split screen.** Android picks the sizes, and Autobahn can't read or change them afterwards.
- **A mirror of the phone's screen, or another app's sound.** You'd have to approve MediaProjection each session. Not tried.
- **A shortcut** that opens the app on the phone.

Browsing a media app's library works as data, without its screen, if the app accepts Autobahn (`E3`). The probe does. We don't
know whether Amazon Music would. Moonfin's public manifest exports a `MediaBrowserService`, so browsing may work, but we don't
know whether it can search.

With notification access, Autobahn paused and resumed Fossify Music Player on the emulator. The player ignored the media
session's own pause and obeyed media keys ([evidence](evidence/assistant-emulator-2026-12-26.md)). Amazon Music and Moonfin
haven't been tried.

### Input into a hosted app

Without the companion there are two ways in: the app accepts events through an interface of its own, or you turn on an
accessibility service in Android's settings. Google Play limits what such a service may do on its own.

The assistant uses the accessibility service to read and operate an app in its window. That needs Android 11, for
`getWindowsOnAllDisplays()`. It worked on the emulator with the probe
([S26](evidence/app/emulator-api37-20261224/README.md)). On the tablet, Android reported the service as crashed, so the test
[supplied its own connection][L]. Where the service can't see the window, the assistant says so.

### What would change this

- **Android or a phone maker.** Autobahn would need one of the permissions or roles above, which takes a partnership or a
  custom system image. We don't support either as a way to install it.
- **The other app.** It could ship a `SurfaceControlViewHost` provider like the probe's `EmbedService`. Setting
  `allowEmbedded` isn't enough. Moonfin (GPL-3.0, Flutter), Organic Maps and AOSP Clock (both Apache-2.0) are open source and
  could take such a change. Amazon Music, Google Maps and Google Clock are closed.
- **Activity Embedding**, on the phone's screen only. The other app has to opt in, or you'd have to make Autobahn your
  assistant app. Neither was tried.
- **A keyboard drawn by Autobahn** could send text to a cooperating app. That isn't built.

### Android behavior that surprised us

- An app can't open even its own first activity on a virtual display it created. A `Presentation` shows there, but doesn't
  count as being present on the display. Android 10's source made an exception for the display's owner. We haven't tried
  Android 10 to 12.
- Creating a display with the raw `ALWAYS_UNLOCKED` flag (`1<<12`) gave no error (`E2e`). We don't know whether the flag did
  anything, so this says nothing about the lock screen.
- Injecting touch from an instrumented test fails with `IllegalArgumentException` instead of `SecurityException`. No public API
  can aim an event at another display, because `MotionEvent` has no public `setDisplayId`.
- The platform's `MediaBrowserService` has no search. Only `androidx.media` and Media3 do, so `:probe` and `:labs` depend on
  `androidx.media`.
- `ActivityInfo.resizeMode` isn't public, so our app census records it as unavailable.

Also not tried without App windows: the lock screen, voice, restoring an app after its process ends, reboots, hosting Car App
Library apps, Companion Device Manager association and `prepareFromSearch`.
[DEVICE_CHECKS.md](DEVICE_CHECKS.md#android-without-app-windows) has the steps for repeating all of this on a real phone.

## Car startup timing

Measured on an emulator with the simulated head unit and a test screen instead of the dashboard, so it doesn't predict a real
car ([evidence](evidence/car-link/emulator-api37-20261219-endurance/README.md)).

Times are in milliseconds from the head unit's version request, as median / p95 of 30 sessions. A cold session is the first in
a new process.

| Profile | Startup | Kind | First acknowledged picture | First working tap | Slowest tap |
| --- | --- | --- | --- | --- | --- |
| wide | serial | cold | 409 / 531 | 468 / 594 | 817 |
| wide | serial | warm | 138 / 153 | 198 / 211 | 216 |
| wide | concurrent | cold | 321 / 350 | 379 / 410 | 468 |
| wide | concurrent | warm | 122 / 142 | 181 / 205 | 208 |
| compact | serial | cold | 327 / 379 | 385 / 435 | 442 |
| compact | serial | warm | 116 / 152 | 172 / 205 | 255 |
| compact | concurrent | cold | 304 / 373 | 362 / 443 | 445 |
| compact | concurrent | warm | 110 / 134 | 168 / 192 | 198 |

## Reproducing

These commands repeat the experiments without App windows:

```sh
./gradlew --offline :probe:assembleDebug :labs:assembleDebugAndroidTest
adb install probe/build/outputs/apk/debug/probe-debug.apk
adb install -t labs/build/outputs/apk/androidTest/debug/labs-debug-androidTest.apk
adb shell am instrument -w dev.quantumbagel.autobahn.labs.test/androidx.test.runner.AndroidJUnitRunner
```

The [evidence README](evidence/windows/emulator-api37-20261217/README.md) has the full commands and the device description.
`python3 docs/evidence/windows/summarize.py <result.json>` prints one line per experiment.

[T]: evidence/windows/tab-s11-api37-20261220/README.md
[L]: evidence/assistant-tablet-2026-12-25.md#live-app-windows-tasks
[W]: evidence/windows/emulator-api37-20261219-app-windows/README.md
[labs]: evidence/windows/emulator-api37-20261217/labs-instrumented.json
