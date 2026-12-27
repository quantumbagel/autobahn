<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# App windows: handover, deadlines and the `Requested` stall: emulator, 2026-12-19

**Emulator (API 37, userdebug), simulated head unit, not hardware.** Everything here was observed on one `userdebug` /
`test-keys` emulator image; the "car" is a `Presentation` on a `VirtualDisplay` the test creates, read by an
`ImageReader`. Retail builds, manufacturer skins and real cars are untested.

## Device

From [`device.txt`](device.txt): Android 17, `ro.build.version.sdk` 37, userdebug, test-keys, `Android SDK built for
arm64`, fingerprint `Android/sdk_phone64_arm64/emu64a:17/CE2A.260420.051.A3/16571990:userdebug/test-keys`, 1280x720 @
240 dpi with the AVD's own override 1280x530 @ 176 dpi (left as found), Clock `com.android.deskclock`. AVD `car-test`
(not this project's), started `-read-only -no-snapshot -no-window -no-audio -no-boot-anim`, not modified. No physical
device was attached. Installed: `:probe` and the `:windows` test APK (package `dev.quantumbagel.autobahn.windows.test`,
which contains the library and plays "the autobahn app"), without `-g`. The only shell command run for a feature was
the companion's documented start command (`adb shell CLASSPATH=<APK> app_process / …CompanionMain`, no `adb root`); it
was stopped only through the app's Turn off (`K_TurnOffTest`) or by the tests themselves. The emulator was shut down
with `adb -s emulator-5554 emu kill`; no emulator process remained. No screenshot and no pixel of any app was saved.

## Defect 3: a pane stayed `Requested` forever

**Reproduced first** (`before-fix-first-pane-after-connect.txt`, `before-fix-logcat.txt`): a pane composed on a still
screen, then the companion started (`M_FirstPaneAfterConnectTest`, a new process each run). **0 of 10** left
`Requested` in 20 s; `launchRequests` was 0 in every run: `openPane` was never sent. Ten earlier runs in which the
companion reconnected to a new process while the pane was being bound all attached (the race below was not hit;
that output was not kept).

**Cause**, traced with temporary logs: when the mode turned on, `AppPaneView` made its `SurfaceView` visible. Inside the
Compose `AndroidView` it was measured and laid out (0x0 → 528x440) in a layout pass that ran during the window's draw,
after the pre-draw in which a `SurfaceView` creates its surface; nothing else changed on screen, so no further frame
came, `holder.surface.isValid` stayed false (checked at +100, +500, +2000 ms) and `surfaceChanged`, which sends the
request, never ran. In the app other drawing usually produced the next frame, hence "about one in five".
**Fix:** when the `SurfaceView` is laid out with a size and no surface, the view asks for one more frame. Also found and
fixed: the app reported `On` before the companion had finished its side of the handshake (it opened its gate before it
had the event channel, and kept the gate open for a new app process), so an early `openPane` could be refused or lose its
"attached" event; the companion now sets the channel, then the gate, then sends `onCompanionReady` (protocol 2), and
counts any event it cannot deliver (`eventsDropped`, 0 in every run here).

**After** (final build, `run5-first-pane-after-connect.txt`): **10 of 10** interactive on the first attempt, no retry;
`On` → leaving `Requested` 0–65 ms, `On` → `Interactive` 253–465 ms.

**Deadlines** (`P_DeadlineTest`, attach deadline set to 1 ms): states `Requested, Requested, Failed`; exactly one
`Retrying(NOT_ATTACHED)`, then `Failed(reason = "the companion did not make the pane's display within 1 ms",
failure = NOT_ATTACHED)`; 0 displays left on the companion.

**Launch series, no caller retry** (`O_LaunchSeriesTest`, each launch a new generation composed as the app composes
it, then closed; time from binding to `Interactive`):

| Series | Interactive on the first attempt | After the one automatic retry | Failed | Median | p90 | Max |
| --- | --- | --- | --- | --- | --- | --- |
| probe, 40 launches | **40 of 40** | 0 | 0 | 248 ms | 286 ms | 450 ms |
| Clock, 20 launches | **20 of 20** | 0 | 0 | 250 ms | 294 ms | 348 ms |

Afterwards 0 displays, 0 panes, 0 tasks on displays, 0 launched tasks alive, 0 events dropped.

## Defect 2: two views for one pane generation

`N_HandoverTest` (probe; the phone's pane composed in the test activity, the car's an `AppPaneView` in a
`Presentation` on an app-created `VirtualDisplay`), nothing thrown on any thread:

- **Handover and back:** tap to count 3 on the phone (pid 10892, pane display 404). The car's view binds the same pane
  id and generation: the probe is interactive in the presentation and its pixels reach the car's `ImageReader`; the
  phone's view shows "Shown on another screen. It comes back here when that screen lets go of it.", has no state and no
  frame. The probe: count **3**, pid 10892, display 404, not restored from saved state (it was resized 528x440 → 600x560).
  The car's view released: the pane is back on the phone, interactive, frames on the phone's surface again (luma variance
  733), the car's probe frames stop (5, and 5 again 1.5 s later), count **3**, same pid and display; a tap on the phone
  then counts 4. Notices `HandedOver`, `HandedBack`.
- **Newer generation in another view:** generation 1 closes (`… Interactive, Closed`), the phone's view shows "Shown on
  another screen", generation 2 gets a new display (406 → 408), one display remains.
- **Older generation bound late:** ignored and counted (`olderGenerationsIgnored` +1), notice
  `OlderGenerationIgnored(generation=4, currentGeneration=5)`, the newer pane stays interactive, nothing opened.
- `F_GenerationAndCyclesTest` (same view, newer generation; 20 two-pane cycles) still passes: late "closed" ignored
  (17 → 18), 20 cycles in 12.2 s, nothing left.

## Full `:windows` instrumented suite: 24 tests, 23 passed, 1 failed once

`test-summary.txt` lists every result. 17 tests from before plus `M_FirstPaneAfterConnectTest` (run 10 times),
`N_HandoverTest` (3), `O_LaunchSeriesTest` (2) and `P_DeadlineTest`. **Failed once:**
`C_ProbePaneTest.t1_tapCountsOnceAtTheRightPointAndCornersMap`: "timed out after 10000 ms waiting for: center: counter
+1 (gestures seen 1, forwarded 1, declined 0, pane Interactive(displayId=352, …); probe lastAction none)": the first tap
right after the pane became interactive was forwarded and the companion reported no delivery error, but the probe saw
no touch. The class then passed 3 of 3 times (`rerun-c.txt`). Not fixed; as far as the logs show, the cause is not in the
code changed here. JVM: 53 tests, all passed.

## Commands

[`commands.txt`](commands.txt) has every adb command of the suite run, in order, with the real APK paths; the
first-connection runs start the companion when the test reports `READY`. Before that, for the reproduction:

```sh
./gradlew --offline :windows:assembleDebugAndroidTest :probe:assembleDebug
adb -s emulator-5554 install probe/build/outputs/apk/debug/probe-debug.apk
adb -s emulator-5554 install -r -t windows/build/outputs/apk/androidTest/debug/windows-debug-androidTest.apk
adb -s emulator-5554 shell pm path dev.quantumbagel.autobahn.windows.test
# x10, each with no companion running; the start command when the test prints READY; the test turns the mode off:
adb -s emulator-5554 shell am instrument -w -r -e companionStartsLater true -e class dev.quantumbagel.autobahn.windows.M_FirstPaneAfterConnectTest dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 shell CLASSPATH=<pm path> app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
# after the suite: C again (3 runs, rerun-c.txt), then the app's Turn off and shutdown
adb -s emulator-5554 shell am instrument -w -r -e class dev.quantumbagel.autobahn.windows.C_ProbePaneTest dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 shell am instrument -w -e class dev.quantumbagel.autobahn.windows.K_TurnOffTest dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 emu kill
```

## Files

`run1`–`run7` raw `am instrument` output (`run5` holds the ten first-connection runs), `start*.txt` what the start
command printed, `observations.tsv` every recorded value, `logcat-autobahn-windows.txt` logcat of this module's two
tags, `before-fix-*` the reproduction, `device.txt`, `test-summary.txt`, `commands.txt`.
