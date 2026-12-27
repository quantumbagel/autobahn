<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:car` reconnect leak fixed: emulator, 2026-12-19

**Emulator (API 37, userdebug), simulated head unit, not hardware.** Nothing here was run on a phone or a car; the
head unit is `:headunit-sim` on an in-memory link inside the test process.

## Device

From [`device.txt`](device.txt): Android 17, `ro.build.version.sdk` 37, `ro.build.type` userdebug, `ro.build.tags`
test-keys, `Android SDK built for arm64`, fingerprint
`Android/sdk_phone64_arm64/emu64a:17/CE2A.260420.051.A3/16571990:userdebug/test-keys`. AVD `car-test` (not this
project's), started `-read-only -no-snapshot -no-window -no-audio -no-boot-anim` and not modified. No physical device
was attached (`adb devices` listed only `emulator-5554`). Only this project's test packages were installed, without
`-g`; no permission or setting was changed through adb. The emulator was shut down with `adb -s emulator-5554 emu kill`
and no emulator process remained.

## The defect

`LifecycleTest.tenConnectStreamEndReconnectCyclesLeakNothing` failed with "coroutines back to 5 (now 9)".

**Cause** (commit `cf7c141`): `CarProjectionHost` followed link liveness with a host-lifetime coroutine,
`signals.followLiveness(link.session.map { it?.messagesReceived })`, which is `collectLatest` over the controller's
current session. `LinkController.session` keeps the ended session, and a session's `messagesReceived` is a `StateFlow`,
which never completes, so one coroutine kept collecting the **ended** session (and held it) until the next attach,
beside `collectLatest`'s own three (a scope, a producer and another scope), which start lazily after the test had read
its baseline. Named, after every cycle (`liveCoroutineNames()`, `car-40-before-log.txt`):

```
link-controller, car-host-events, car-host-state, car-host-surface,
car-host-liveness → ScopeCoroutine → ProducerCoroutine → ScopeCoroutine → StandaloneCoroutine (the ended session's collector)
```

**Not a growing leak:** over 40 cycles the count was 9 after every cycle (`[9, 9, … 9]`, 40 values), so the extra
coroutines were constant; but one of them belonged to a session that had ended, and none of them was a child of the
session or stopped at its teardown. The test's counting was right to flag it (its baseline of 5 had only caught the
relay's outer coroutine before it started its inner ones), so the leak was fixed, not the threshold.

**Fix:** each session's reader reports every message heard straight into the flow (`CarSession(onMessageReceived)`,
passed by `LinkController(onMessageReceived)`, wired by `hostLinkController`): no coroutine, nothing outlives a session.

## Results

| Run | Before the fix | After the fix |
| --- | --- | --- |
| `LifecycleTest.fortyCyclesDoNotGrowTheCoroutineCount` (new): count after cycles 1, 10, 20, 40 | 9, 9, 9, 9 against a baseline of 5 (fails) | 4, 4, 4, 4 against a baseline of 4, the same 4 named coroutines (passes) |
| `LifecycleTest.tenConnectStreamEndReconnectCyclesLeakNothing` | fails (`../../app/emulator-api37-20261219/car-lifecycle-rerun.txt`) | passes, alone and in the suite |
| `HostLinkCyclesTest` (new JVM test, real controller, sessions and simulator, virtual time, 40 cycles) | idle 5, 6 after each of 40 cycles (`car-jvm-red.txt`, the old wiring put back for the run) | idle 1, 1 after each of 40 cycles; ≥ 3 heard per 2 s while streaming, none after the end |

**Full `:car` instrumented suite: 22 tests, 22 passed** (`car-instrument-raw.txt`, `test-summary.txt`): the 21 of
before plus `fortyCyclesDoNotGrowTheCoroutineCount`. `SensorFlowTest` (liveness on the public flow, now fed by the
reader) passed. JVM: `:car` 78, `:link` 74, `:headunit-sim` 59 tests, all passed.

## Commands

```sh
./gradlew --offline :car:assembleDebugAndroidTest
adb -s emulator-5554 install -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
# before the fix (the new test only):
adb -s emulator-5554 shell am instrument -w -r -e class dev.quantumbagel.autobahn.car.LifecycleTest#fortyCyclesDoNotGrowTheCoroutineCount dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner > car-40-before.txt
adb -s emulator-5554 logcat -d -s LifecycleTest:I > car-40-before-log.txt
# after the fix:
adb -s emulator-5554 shell am instrument -w -r -e class dev.quantumbagel.autobahn.car.LifecycleTest#tenConnectStreamEndReconnectCyclesLeakNothing,dev.quantumbagel.autobahn.car.LifecycleTest#fortyCyclesDoNotGrowTheCoroutineCount dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner > car-lifecycle-after.txt
adb -s emulator-5554 logcat -d -s LifecycleTest:I > car-40-after-log.txt
# the full suite (final build):
adb -s emulator-5554 install -r -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r -e timingSessions 10 dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner > car-instrument-raw.txt
adb -s emulator-5554 logcat -d -s LifecycleTest:I > car-full-suite-lifecycle-log.txt
./gradlew --offline :car:testDebugUnitTest --tests 'dev.quantumbagel.autobahn.car.service.HostLinkCyclesTest'
adb -s emulator-5554 emu kill
```

Device properties: `adb shell getprop <name>`, `wm size`, `wm density` (read only).
