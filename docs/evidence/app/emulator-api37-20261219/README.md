<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:app` on an emulator, 2026-12-19

**Emulator (API 37, userdebug), simulated head unit, not hardware.** Nothing here was run on a phone, a tablet or a car.
This was the first time the app ran anywhere.

## Device

| Property                   | Value                                                         |
| -------------------------- | ------------------------------------------------------------- |
| AVD                        | `car-test` (not this project's), started `-read-only -no-snapshot -no-window -no-audio -no-boot-anim` |
| `ro.build.version.release` | 17                                                            |
| `ro.build.version.sdk`     | 37                                                            |
| `ro.build.type`            | userdebug                                                     |
| `ro.build.tags`            | test-keys                                                     |
| `ro.product.model`         | Android SDK built for arm64                                   |
| Screen                     | 1280×720 physical, override 1280×530 at 176 dpi (the AVD's own; not changed) |
| Clock app                  | `com.android.deskclock` (`/product/app/DeskClock/DeskClock.apk`) |

No physical device was attached. Only this project's packages were installed, always without `-g`: no permission,
app-op or setting was granted or changed through adb. The only shell command run for a feature was the App windows
companion, exactly as the app's page showed it (with `-s emulator-5554` added, the only device), and its stop
command. The emulator was shut down with `adb -s emulator-5554 emu kill`; no emulator process remained.

## Commands

```sh
adb -s emulator-5554 install -t app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Phase A, companion never started (fresh install)
adb -s emulator-5554 shell am instrument -w -r -e class dev.quantumbagel.autobahn.it.S1_FirstLaunchTest,dev.quantumbagel.autobahn.it.S2_EditRoundTripTest dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 shell am force-stop dev.quantumbagel.autobahn
adb -s emulator-5554 shell am instrument -w -r -e class dev.quantumbagel.autobahn.it.S2b_RestoredAfterForceStopTest dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 shell am instrument -w -r -e class dev.quantumbagel.autobahn.it.S3_SimulatedDriveTest,dev.quantumbagel.autobahn.it.S4_CarBenchTest,dev.quantumbagel.autobahn.it.S5a_AppWindowsOffTest dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
# Phase B: the command S5a read from the turn-on page (this install's path), then the on-mode tests
adb -s emulator-5554 shell CLASSPATH=/data/app/~~mgcVTujCFua9dY26PND8Zw==/dev.quantumbagel.autobahn-sU9OpSBwLU03PIj_lVHYSA==/base.apk app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
adb -s emulator-5554 shell am instrument -w -r -e class dev.quantumbagel.autobahn.it.S5b_AppWindowsOnTest dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
# (S5b ends with the page's Turn off.) Phase C: start it again; S5c ends it with the page's stop command
adb -s emulator-5554 shell CLASSPATH=/data/app/~~mgcVTujCFua9dY26PND8Zw==/dev.quantumbagel.autobahn-sU9OpSBwLU03PIj_lVHYSA==/base.apk app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
adb -s emulator-5554 shell am instrument -w -r -e class dev.quantumbagel.autobahn.it.S5c_RelaunchAndLostTest dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner
# :car's suite
adb -s emulator-5554 install -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r -e timingSessions 10 dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner
```

The run used `am instrument` rather than `connectedDebugAndroidTest`, so nothing is installed with every permission granted and the
results survive. No Compose UI test artifacts are in the catalog: the suite drives the real activity with touches
injected through the instrumentation at points from `:core`'s solved layout, and reads Home's state holder,
accessibility nodes of autobahn's own window and pixel copies of its own surfaces.

## Results (final build, fresh install): 10 of 10 app tests pass

| # | Scenario | Result | Key evidence (`observations.txt`) |
| - | -------- | ------ | --------------------------------- |
| 1 | Fresh install, permissions denied: first-launch choice, This device, Home with rail and tiles, a real counter tap | pass | RECORD_AUDIO and POST_NOTIFICATIONS not granted; Home drawn at `:core`'s rect (rail Home `Rect(0, 26 - 123, 114)` solved and drawn); clock, counter, vehicle ("No car connected"); counter 0 → 1 |
| 2 | Replace, divider drag, Undo, Save as "Trip"; activity closed and launched again; then `am force-stop` and a new process | pass | p1 → Empty; p1 `123..697` → `123..805` px by the drag; Undo restores; "Trip" restored after relaunch and in a new process. **The network was not cut** (that needs a settings change): `Active default network: 101` |
| 3 | Debug simulated drive: edit mode refused while driving, open after verified Park | pass | refusal shown: "Editing the layout is unavailable because the car is moving. It becomes available when the car is in Park."; after the drive: "The car is in Park.", edit mode opens |
| 4 | Car bench with the real dashboard: frames, a head-unit tap on the counter, keys, sensor replay, stop | pass | car profile 1744×720 @ 240; tap at frame (1441, 357) → counter 0 → 1 on the phone too; HOME → Home menu, BACK → closed, voice key → Talk on the car; 30 km/h from `head-unit (simulated)` on the tile; order `[RELEASING, RELEASED, OFF_TRIP]` |
| 5 | App windows off; turn-on page; companion on: Clock beside the counter, counter tap, frames, package on top, resize, swap, Home, car picture; Turn off; restart and `pkill` | pass | page command contains `applicationInfo.sourceDir` = `pm path`; picker rows "Needs App windows"; then Clock `INTERACTIVE`, `topResumedActivity=…deskclock/.DeskClock`, luma variance > 900; surface follows the drag; on the bench the phone says "Running on the car screen." and the car's keyframe size changes with the pane; Turn off and `pkill autobahn-appwin` both fall back to the library's placeholder with "Open on this phone instead"; 5 of 5 relaunches interactive |
| 6 | Assistant off: Talk explains itself, no microphone prompt | pass | Talk availability OFF; `topResumedActivity` stays autobahn; RECORD_AUDIO denied |

## `:car` instrumented suite: 21 tests, 20 pass, 1 fails

All five never-run tests passed: `SensorFlowTest` (2), `DiscoveryFactsTest` (2), `AudioTest.aReplyInAnyOtherSixteenBitFormatIsConvertedAndDelivered`, and the surface-order assertions inside `LifecycleTest`'s other three tests.
**Fails:** `LifecycleTest.tenConnectStreamEndReconnectCyclesLeakNothing`: `timed out after 10000 ms waiting for coroutines back to 5 (now 9)`, in the full run and again when run alone (`car-lifecycle-rerun.txt`). Not fixed here, because it is not in `:app`.

## What the run found

- **App bug, fixed:** the app's `assistant_off_title`/`assistant_off_body` had the same names as `:assistant-android`'s and silently replaced the library's Talk text with an outdated sentence ("Talk will open the assistant in a later build"). The app's strings were renamed, and `ResourceNamesTest` now checks that none shares a library's name.
- **App bug, fixed (crash):** when the car picture appeared, the phone's and the car's `AppPane` were briefly bound to the same pane id and generation, and `:windows` threw `IllegalArgumentException: pane 1: generation 2 is not newer than 2` on the main thread, ending the process. The app now hands live app panes from one host to the other with a new generation (`AppPaneIntent.Host`).
- **Intermittent, worked around in the app:** in about one launch in five right after the companion connected, the pane stayed `Requested`: no `openPane` reached the companion and nothing timed out. The app now gives an attempt still requested after 8 s one new attempt; 15 of 15 launches were interactive afterwards. Cause not found in `:windows`.
- **Gear delivery on the bench:** `:vehicle`'s Automatic learner concluded "repeats its gear regularly" for the simulated head unit in one run and "only when it changes" in another, so a held Park cannot be assumed. The tests set the Car screen page's "Reports only on change" for the bench car and then saw Park held 4 s after the last report while the link was heard.
- Connecting the bench car restored that car's remembered screen ("Trip"): per-car preferences work, and a car connection can change the phone's screen.

## Files

`1-…`–`5-…`: raw `am instrument -r` output of the final runs; `observations.txt`: every observation the suite wrote;
`companion-start-1.txt`: what the companion printed; `car-instrument-raw.txt`, `car-lifecycle-rerun.txt`: `:car`'s
suite; `home-own-tiles.png`: autobahn's Home with only its own tiles.
