<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:car` startup timing, 30 cold and 30 warm sessions per configuration: emulator, 2026-12-19

**Emulator (API 37, userdebug), simulated head unit, in-memory link, test composable (not the real dashboard).**
The timings say nothing about a real head unit, a car, a phone or USB: the head unit is `:headunit-sim` in the test process, the
link is in memory, and the picture is `:car`'s bench counter screen, not autobahn's dashboard. Device:
[`device.txt`](device.txt). AVD `car-test`, read-only, not modified; no physical device attached; only this project's test
APK installed, without `-g`.

## What was measured

`TimingRunTest.oneConfiguration`, one configuration per `am instrument` invocation, for serial and concurrent output
startup (encoder, then display and presentation; or display and presentation while the encoder starts) and the wide
(1920 × 1080 frame, picture 1744 × 720 at 240 dpi) and compact (800 × 480 at 160 dpi) simulated head units.

- **Cold**: the only session of a test process that `am instrument` had just started (class loading, the first encoder,
  the first presentation of the process). 30 invocations per configuration.
- **Warm**: one discarded warm-up session, then 30 sessions in the same process, each started 2 s after the previous one
  ended. One invocation per configuration.
- **124 test process starts** in all: 4 × 30 cold + 4 warm. 240 measured sessions.

Every mark of every session is in [`car-timing-sessions.jsonl`](car-timing-sessions.jsonl) (one JSON line per session,
milliseconds since the version request, plus the encoder used and, for cold sessions, process start → attach).
"VR" is the head unit's version request. **First acknowledged picture**: the link's `FIRST_FRAME_ACKNOWLEDGED`, the first
picture frame (not the codec configuration) the head unit acknowledged; it does not check what the frame shows.
**First working tap**: a tap the simulator sends right after streaming began that the counter consumed and counted
(marked on the UP); this is the "usable" point. There is no splash screen on this path (the presentation hosts the app's
composable directly), and a frame or a splash alone can never set the tap mark.

## Results

| Profile | Startup | Kind | Sessions | Failures | VR → first acknowledged picture, median / p95 ms | VR → first working tap, median / p95 ms | Slowest tap ms |
| --- | --- | --- | --- | --- | --- | --- | --- |
| wide | serial | cold | 30 | 0 | 409 / 531 | 468 / 594 | 817 |
| wide | serial | warm | 30 | 0 | 138 / 153 | 198 / 211 | 216 |
| wide | concurrent | cold | 30 | 0 | 321 / 350 | 379 / 410 | 468 |
| wide | concurrent | warm | 30 | 0 | 122 / 142 | 181 / 205 | 208 |
| compact | serial | cold | 30 | 0 | 327 / 379 | 385 / 435 | 442 |
| compact | serial | warm | 30 | 0 | 116 / 152 | 172 / 205 | 255 |
| compact | concurrent | cold | 30 | 0 | 304 / 373 | 362 / 443 | 445 |
| compact | concurrent | warm | 30 | 0 | 110 / 134 | 168 / 192 | 198 |

Percentiles by the nearest-rank method (`:link`'s `TimingSummary`). Failures: **0 of 240** (counted apart; none to
exclude). Cold only, test process start → attach (before VR, not in the table): median 165 ms, p95 205 ms, max 311 ms.
Encoders: `c2.android.avc.encoder` 1920 × 1080 at 30 fps, 6 Mbit/s, and 800 × 480 at 30 fps, 1.1 Mbit/s (software).

All 8 emulator groups met the startup targets from VR to the first working tap on Home: p95 under 3 s cold and 1.5 s
warm. Cold p95 ranged from 410–594 ms and warm p95 from 192–211 ms. The concurrent startup was
faster than serial when cold on the wide profile (p95 410 against 594 ms); elsewhere the two were within about 40 ms.
None of this predicts a real head unit: real USB, a real car's TLS and discovery timing, a hardware encoder and the real
dashboard are all absent.

## Full `:car` instrumented suite

[`car-instrument-raw.txt`](car-instrument-raw.txt), [`car-test-summary.txt`](car-test-summary.txt): **23 tests, 22
passed, 1 skipped** (`oneConfiguration`, which skips itself without `-e timingKind` and ran separately above).

## Commands

```sh
./gradlew --offline :car:assembleDebugAndroidTest
adb -s emulator-5554 install -r -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
# 30 x per configuration (the first with -e timingReset true):
adb -s emulator-5554 shell am instrument -w -r -e timingKind cold -e timingMode serial|concurrent -e timingProfile wide|compact -e class dev.quantumbagel.autobahn.car.TimingRunTest#oneConfiguration dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner
# once per configuration:
adb -s emulator-5554 shell am instrument -w -r -e timingKind warm -e timingMode serial|concurrent -e timingProfile wide|compact -e timingSessions 30 -e class dev.quantumbagel.autobahn.car.TimingRunTest#oneConfiguration dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 pull /sdcard/Android/data/dev.quantumbagel.autobahn.car.test/files/car-timing/sessions.jsonl car-timing-sessions.jsonl
# the full suite:
adb -s emulator-5554 shell am instrument -w -r -e timingSessions 10 dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner > car-instrument-raw.txt
```

[`car-timing-commands.txt`](car-timing-commands.txt) lists all 124 invocations in order; `car-timing-raw.txt` their raw
output; `car-timing-summary.md` the table as computed.
