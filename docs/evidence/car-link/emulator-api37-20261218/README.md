<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:car` instrumented run: Android 17 emulator, 2026-12-18

**This is an emulator and a simulated head unit, not a phone and not a car.** The receiver is `:headunit-sim`
running inside the test process on an in-memory link; the encoder, virtual display, `Presentation`, input dispatch,
Keystore and audio paths are the real ones. The emulator has no USB accessory support, so **the USB path was not
exercised at all**. Nothing here is hardware verification or car compatibility.

## Device

| Property                          | Value                                                                                 |
| --------------------------------- | ------------------------------------------------------------------------------------- |
| `ro.build.version.release`        | 17                                                                                    |
| `ro.build.version.sdk`            | 37                                                                                    |
| `ro.build.type`                   | userdebug                                                                             |
| `ro.build.tags`                   | test-keys                                                                             |
| `ro.build.fingerprint`            | `Android/sdk_phone64_arm64/emu64a:17/CE2A.260420.051.A3/16571990:userdebug/test-keys` |
| `ro.product.model` / `ro.hardware` | Android SDK built for arm64 / ranchu                                                 |
| `ro.build.version.security_patch` | 2026-08-05                                                                            |
| Encoder used                      | `c2.android.avc.encoder` (software), 1920×1080@30, 6 Mbit/s, Baseline, level 4        |
| Emulator                          | AVD `car-test`, already running read-only (`-read-only -no-snapshot -no-window -no-audio -no-boot-anim`, started 2026-12-17 20:43); reused, not modified |

No physical device was attached. Only `dev.quantumbagel.autobahn.car.test` (the `:car` library plus its tests) was
installed. No permission, app-op or setting was granted or changed through adb. The screen-off observation pressed the
power key through the instrumentation's shell (`input keyevent KEYCODE_SLEEP` / `KEYCODE_WAKEUP`, `wm dismiss-keyguard`)
as a test stimulus; production code runs no shell command.

## Commands (exact)

```sh
./gradlew --offline :car:testDebugUnitTest :car:lintDebug :car:assembleDebug :car:assembleRelease :car:assembleDebugAndroidTest
adb -s emulator-5554 install -r -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r -e timingSessions 10 dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner > instrument-raw.txt
adb -s emulator-5554 pull /sdcard/Android/data/dev.quantumbagel.autobahn.car.test/files/car-timing.json
adb -s emulator-5554 pull /sdcard/Android/data/dev.quantumbagel.autobahn.car.test/files/car-screen-off.json
```

`am instrument` was used instead of `connectedDebugAndroidTest` so the result files survive (Gradle uninstalls the
test package when it finishes).

## Files

| File                  | What                                                                                   |
| --------------------- | -------------------------------------------------------------------------------------- |
| `instrument-raw.txt`  | Raw `am instrument -r` output                                                          |
| `test-summary.txt`    | Per-test PASS/FAIL from it: **16 run, 16 passed, 0 failed**                            |
| `car-timing.json`     | 10 cold + 10 warm sessions each for serial and concurrent startup, per-session marks   |
| `car-screen-off.json` | What happened with the emulator screen off and on                                       |

## Results

Startup, milliseconds from the receiver's version request (median / p95, 10 sessions each, 0 failures).
Label: **emulator, simulated receiver, in-memory link.**

| Startup    | Kind | → first frame acknowledged | → first working tap | video ready → output ready |
| ---------- | ---- | -------------------------- | ------------------- | -------------------------- |
| serial     | cold | 138 / 234                  | 201 / 297           | 50 / 114                   |
| serial     | warm | 130 / 171                  | 190 / 234           | 35 / 62                    |
| concurrent | cold | 154 / 208                  | 208 / 270           | 57 / 124                   |
| concurrent | warm | 139 / 254                  | 199 / 316           | 60 / 148                   |

"Cold" here is a new host, binding, encoder and presentation in the same process after a GC, not a process or
device cold start. "First frame acknowledged" is the link's mark (the codec config's acknowledgement counts). The
first working tap is a simulated tap sent as soon as streaming began. An earlier run the same day gave the opposite
ordering of serial and concurrent medians (concurrent faster by 10–30 ms); the difference is within run-to-run noise
on this emulator, so serial stays the default. These numbers say nothing about a phone's USB stack or a car.

Screen off (emulator, insecure keyguard): the app-owned virtual display was **not** paused, frames kept reaching the
simulated receiver, a tap while off reached the UI and its change was encoded, and after screen on taps still worked.
A stock phone with a secure lock screen may behave differently; that is untested.
