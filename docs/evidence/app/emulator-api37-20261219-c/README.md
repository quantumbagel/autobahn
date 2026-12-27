<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:app` on an emulator, 2026-12-19 (third run)

**Emulator (API 37, userdebug), simulated head unit, not hardware.** Nothing here ran on a phone, a tablet or a car;
the head unit is `:headunit-sim` on an in-memory link (`:car`'s debug bench) and no row exercised USB.

## Device and setup

Android 17, SDK 37, `userdebug`, `test-keys`, `Android/sdk_phone64_arm64/emu64a:17/CE2A.260420.051.A3/16571990:userdebug/test-keys`,
1280×720 with the AVD's own override 1280×530 @ 176 dpi, left as found ([`device.txt`](device.txt)). AVD `car-test`
(not this project's) started `-read-only -no-snapshot -no-window -no-audio -no-boot-anim`; `adb devices` showed nothing
attached before the start and no emulator was running; boot was polled with separate bounded calls; everything targeted
`-s emulator-5554`. Installed without `-g`: the app, its test APK and `:probe`. No permission, app-op or setting was
changed through adb. The only other `adb shell` command was the App windows start command exactly as the app displayed
it for this install (S5a records it). Shut down with `adb -s emulator-5554 emu kill`; afterwards no emulator process
remained. The suite's own UiAutomation shell use is as before (`input keyevent`, `wm dismiss-keyguard`, `dumpsys`).

## Commands (final build, fresh install)

```sh
adb -s emulator-5554 uninstall dev.quantumbagel.autobahn
adb -s emulator-5554 install -t app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 install -t probe/build/outputs/apk/debug/probe-debug.apk      # once, at the start
R=dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner; P=dev.quantumbagel.autobahn.it
adb -s emulator-5554 shell am instrument -w -r -e class $P.S1_FirstLaunchTest,$P.S2_EditRoundTripTest $R          # 1-s1-s2.txt
adb -s emulator-5554 shell am force-stop dev.quantumbagel.autobahn
adb -s emulator-5554 shell am instrument -w -r -e class $P.S2b_RestoredAfterForceStopTest $R                      # 2-s2b.txt
adb -s emulator-5554 shell am instrument -w -r -e class $P.S3_SimulatedDriveTest,$P.S4_CarBenchTest,$P.S5a_AppWindowsOffTest $R  # 3-…
adb -s emulator-5554 shell am instrument -w -r -e class $P.S7_ProfilesTest,$P.S8_ArrangeAndFitTest,$P.S9_BenchCarTest,$P.S10_MediaAndPlacesTest,$P.S11_AppearanceTest $R  # 4c-…
adb -s emulator-5554 shell CLASSPATH=/data/app/~~7rR47CNfp8tEKPW3pCtdxQ==/dev.quantumbagel.autobahn-v6KMWaL67Zqyrwgs52CVPw==/base.apk app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
adb -s emulator-5554 shell am instrument -w -r -e class $P.S6_HandoverAndLaunchesTest,$P.S12_AppPaneGateTest $R   # 5-s6-s12.txt
adb -s emulator-5554 shell am instrument -w -r -e class $P.S5b_AppWindowsOnTest $R                                # 6-s5b.txt (ends with Turn off)
adb -s emulator-5554 shell CLASSPATH=…same path… app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
adb -s emulator-5554 shell am instrument -w -r -e class $P.S5c_RelaunchAndLostTest $R                             # 7-s5c.txt
```

(The variables are shorthand here; each command was run with the names written out.)

## Results

| Suite                                                       | Result                                                                                                                                                                                                                                                                                                                                                             |
| ----------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| Existing app suite (S1, S2, S2b, S3, S4, S5a, S5b, S5c, S6) | **12 of 12** on the final build. First attempts with this session's app changes: S2 failed waiting for the content picker's "Empty" row, which the screen no longer showed (test defect, below); one of S3/S4/S5a failed in a run that overlapped another command and was not examined; both passed after the fix, and every existing test passed in the final run |
| New tests (S7–S12)                                          | **12 of 12** on the final build (`4c-new-s7-s11.txt` 11 of 11, `5-s6-s12.txt` S12 1 of 1). `4a-…` is the run before the S9 fix (10 of 11), `4b-…` S9 after it (3 of 3)                                                                                                                                                                                             |

| New flow                                                       | Result | Key evidence ([`observations.txt`](observations.txt))                                                                                                                                                                                                                                                                                                                                                                                                                   |
| -------------------------------------------------------------- | ------ | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Profile export, then import (S7 t1)                            | pass   | The page's own `ProfileFiles.write`/`readCapped` on `file://` URIs of files the test made in the app's cache (**the system picker was not automated**), then the page's controller while the Profiles page is shown: 26 968 bytes written and read back byte-identical; after changing the screen and theme, import with replace → `Applied`, layout and theme mode back, "Round trip" among the named screens                                                          |
| Older layout import (S7 t2)                                     | pass   | Synthetic fixture (no real data): previewed (Clock, Trip, rail edge, text size, accent mapped; two missing synthetic apps), applied by copy (`p1=clock, p2=Empty, p3=trip`), file untouched (SHA-256), Undo restores. A variant whose Trip tile would be 150 dp tall here is shown as not fitting, with no import offered. A 266 272-byte file: read to one byte past the cap, refused `TOO_LARGE`, the page shows "Not imported: the file is too large to be a layout" |
| Arrange for (S8 t1)                                            | pass   | Wide car (own arrangement), compact car (given its own), this phone; a swap on each changed only that arrangement; saved as "Two cars", switched away and back: wide `[p2, p1, p3]`, compact `[p3, p2, p1]`, the phone the wide one, no fit problems on any                                                                                                                                                                                                             |
| Does not fit (S8 t2)                                           | pass   | Developer-forced portrait preset: "This screen does not fit this display: Clock (pane p1) would be 131.8 × 826.3 dp on Portrait phone …" with Edit. The car picture's notice uses the same validator on the car's profile; on the bench's wide car there was nothing to show, so **the car-side text itself was not observed**                                                                                                                                          |
| Per-car default screen on a bench connect (S9 t1)              | pass   | Tiles-only default restored at connect while `Unknown(NO_FRESH_DATA)`; a default with the Places tile (needs Park) while the simulated car drives: the phone's screen stays, no refusal notice, the car's remembered `lastScreen` stays "Bench tiles" (not overwritten with "Phone"); the first Park batch → restored 52–108 ms later                                                                                                                                   |
| Sensor-channel loss on the bench (S9 t2)                       | pass   | Held Park (`HELD`, all four sensors declared), then the simulated head unit closes the sensor channel: `Unknown(SENSORS_LOST)` 51–56 ms later, Home restricted, edit refused, still restricted 3 s later; the vehicle tile says "Car sensors lost" and the reason; the Car screen page shows the same reason                                                                                                                                                            |
| Trip and tire-pressure tiles on the bench (S9 t3)              | pass   | Both drawn with no car ("Unknown", "No reading received", "The car has not reported its tire pressure recently.") and during a replayed drive (the simulated head unit sends neither, so both stay explicitly unknown); both on the car's solved layout                                                                                                                                                                                                                 |
| Media tile without notification access (S10 t1)                | pass   | "See what is playing" and how to allow it; a `MediaSession` of the test's own process, playing "Synthetic Song", is **not** shown (reading sessions needs notification access, which was never granted): the expected, honest result. The tile is its own button: a tap opened `com.android.settings/.Settings$NotificationAccessDetailsActivity`; the test went Back without switching anything on                                                                     |
| Places tile and text entry (S10 t2)                            | pass   | Simulated drive moving: the tile says "Typing waits for Park", a header tap opens nothing, the sheet asked for directly is refused: "Typing is unavailable because the car is moving. …"; at verified Park the header tap opens the destination sheet                                                                                                                                                                                                                   |
| Backgrounds and high contrast (S11 t1)                         | pass   | Dusk, Grid, Contours in day and night, and high contrast, each rendered; contrast of primary text measured on screenshot pixels (WCAG 2 relative luminance, median background vs. 1st/99th-percentile text): counter digits 14.73–21.00, rail "Home" 14.49–21.00 (AA needs 4.5)                                                                                                                                                                                         |
| Large text in the rail (S11 t2)                                | pass   | The same renderer in this window with font scale 2.0 (through Compose's density, as the configuration would give it; **the system setting was not changed**; the app honours the system scale up to 1.3) and the document's text size 1.5, four rail items: bounds disjoint, 0 px drawn between items (the items abut, gaps 0 px)                                                                                                                                       |
| Hosted app pane and the interaction gate (S12, App windows on) | pass   | Stock Clock in a pane, debug simulated drive: off-trip and at the drive's initial verified Park the taps were forwarded; the first tap once `Driving` was seen was declined (`gesturesForwarded` 2 → 2, `gesturesDeclined` 0 → 1, `:windows`' own counters); Back while driving declined (`inputsDeclined` +1: design question D5 confirmed); at the second verified Park forwarded again (3 / 1 at the end)                                                            |

## What the run found

- **Test defect, fixed:** the content picker is now taller than this 530 px screen (media, places, trip and tire tiles were
  added after the last run), so S2 and S5a waited for rows the screen did not show. The suite now scrolls to them.
- **App bug, fixed (debug only):** the bench handed the car link back to USB whenever its host's state read as "no car",
  which is also true for a moment while a **second** bench session opens (the previous session's surface is released).
  A reconnect then ran with the USB source: the bench car was never identified and its preferences were looked up
  under the picture's key. It now hands back only when a session started by the latest connect has ended.
- **App bug, fixed:** an older-layout preview was checked only on `:core`'s reference display (the wide car), so the page
  offered an import that the edit pipeline then refused on this device. The preview is now checked on every display
  the editor checks and says so before anything is offered.
- **Not investigated:** the Clock pane's attempt number rose by one at times after a tap in it (25 → 26 after the first
  tap while driving, 1 → 2 → 3 in development runs), i.e. `:core`'s runtime started Clock again; the test waits for
  `Interactive` before each tap. No cause was established; it may be the tap changing what Clock shows.
- **State left by the suite:** S10 t1's tap on the media tile switches on the assistant library's own media opt-in (an
  app setting), so its second run showed the "open Android's switch" text instead of "allow"; Android's notification
  access was never granted.

Not kept: logcat (it records other apps) and screenshots (S11 measures them on the device and discards them).

## Files

`1-…` to `7-…`: raw `am instrument -r` output (`4a-…` before and `4b-…` after the S9 fix); `companion-start-*.txt`: what
the companion printed; `observations.txt`: every observation of the final runs; `device.txt`: the properties above.
