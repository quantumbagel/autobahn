<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# App windows mode: Android 17 emulator, 2026-12-19

**Emulator (API 37, userdebug), not hardware.** Everything here was observed on one `userdebug` / `test-keys`
emulator image. Retail builds and manufacturer skins are untested; nothing here is hardware verification.

## Device

From [`device.txt`](device.txt): Android 17, `ro.build.version.sdk` 37, `ro.build.type` userdebug, `ro.build.tags`
test-keys, fingerprint `Android/sdk_phone64_arm64/emu64a:17/CE2A.260420.051.A3/16571990:userdebug/test-keys`,
physical 1280x720 @ 240 dpi with the AVD's own override 1280x530 @ 176 dpi (left as found), keyboard
`com.android.inputmethod.latin/.LatinIME`. AVD `car-test` started `-read-only -no-snapshot -no-window -no-audio
-no-boot-anim`; not modified. No physical device was attached. **Companion UID: 2000 (shell)**, parent PID 1 after
the adb command returned (`run2-main.txt`, `companionProcess`).

## What ran

Installed (ours only): `:probe` (`probe-debug.apk`) and the `:windows` test APK
(`windows-debug-androidTest.apk`, package `dev.quantumbagel.autobahn.windows.test`, which contains the library, so
it plays "the autobahn app" here). Same debug key, so the test holds the probe's signature permission. The companion
was started with plain `adb shell` (no `adb root`); no permission, appop or setting was changed through adb.

```sh
./gradlew --offline :windows:assembleDebugAndroidTest :probe:assembleDebug
adb -s emulator-5554 install probe/build/outputs/apk/debug/probe-debug.apk
adb -s emulator-5554 install -t windows/build/outputs/apk/androidTest/debug/windows-debug-androidTest.apk
adb -s emulator-5554 logcat -c
# 1. no companion running
adb -s emulator-5554 shell am instrument -w -e class dev.quantumbagel.autobahn.windows.A_ModeOffTest dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner > run1-mode-off.txt
# 2. the exact command run 1 printed (guideCommand), then the main suite
adb -s emulator-5554 shell CLASSPATH=/data/app/~~SwyObpTcStGfkgOqiD3y6w==/dev.quantumbagel.autobahn.windows.test-dXF3tA0J56NVri5x0OHeGw==/base.apk app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain > start1.txt
adb -s emulator-5554 shell am instrument -w -e class dev.quantumbagel.autobahn.windows.B_ConnectAndClockTest,dev.quantumbagel.autobahn.windows.C_ProbePaneTest,dev.quantumbagel.autobahn.windows.D_TwoPaneTest,dev.quantumbagel.autobahn.windows.E_PresentationTest,dev.quantumbagel.autobahn.windows.F_GenerationAndCyclesTest,dev.quantumbagel.autobahn.windows.G_ObservationsTest dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner > run2-main.txt
# 3. the app's Turn off (the companion from step 2 reconnected to the new test process by itself)
adb -s emulator-5554 shell am instrument -w -e class dev.quantumbagel.autobahn.windows.K_TurnOffTest dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner > run3-turn-off.txt
# 4. the same start command again (> start2.txt), then the companion is ended from outside mid-session
adb -s emulator-5554 shell am instrument -w -e class dev.quantumbagel.autobahn.windows.J_CompanionLostTest dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner > run4-companion-lost.txt
# 5. the same start command again (> start3.txt), then the app is updated underneath it
adb -s emulator-5554 install -r -t windows/build/outputs/apk/androidTest/debug/windows-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -e class dev.quantumbagel.autobahn.windows.L_OutdatedCompanionTest dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner > run5-outdated-companion.txt
adb -s emulator-5554 pull /sdcard/Android/data/dev.quantumbagel.autobahn.windows.test/files/windows/observations.txt observations.tsv
adb -s emulator-5554 logcat -d -v time -s AutobahnWindows:V AutobahnWindowsTest:V > logcat-autobahn-windows.txt
adb -s emulator-5554 emu kill
```

Device properties were read with `adb shell getprop <name>`, `wm size`, `wm density` and
`settings get secure default_input_method` (read only). `connectedAndroidTest` was not used because it uninstalls the APKs between runs, and steps 3 to 5 depend on what runs in between.

## Result

**17 instrumented tests, 17 passed** (2 + 12 + 1 + 1 + 1). JVM unit tests: 36, all passed.

| Test                                          | Observed (emulator, not hardware)                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| --------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Mode off                                      | Placeholder "App windows are off" with the button "Turn on app windows"; no pane opened, `launchRequests` 0; the guide's command names the real APK path                                                                                                                                                                                                                                                                                                                      |
| Connect                                       | `On(1.0.0, all 9 capabilities)`; an isolated-process caller (uid 99004) got `SecurityException` twice, `refusedCalls` 0 → 2                                                                                                                                                                                                                                                                                                                                                   |
| Clock                                         | States in order Requested → Attached → FrameSeen → AppConfirmed → Interactive; top `com.android.deskclock/.DeskClock`; frame luma variance 1869; a tap at (0.875, 0.94) of the display changed the picture. That tap opened Clock's notification settings (Settings on top): the pane left Interactive with `AppLeft`; Back returned to Clock, confirmed again                                                                                                                |
| Probe                                         | One tap = one increment at the exact pixel (center and four corners of the tap region, ±0 px); 480 → 478 dp: probe reports 528x526 px = 480.0 x 478.18 dp, counter kept; tap on the text field: focus, `imeActive`, `imeVisible` true, keyboard window on the pane's display (dumpsys, observation only); text `autobahn` arrived (key events into the pane's display, read back through accessibility); first Back closed the keyboard, second Back ended the probe activity |
| Two panes                                     | A tap in Clock's pane left the probe's counter at 1; resize kept it (the activity was not recreated on this build); after swapping rectangles both kept their displays and taps landed; closing Clock left 1 display and the probe answering; moving the probe's task into Clock's pane worked after the 1 px relayout                                                                                                                                                        |
| Presentation                                  | Probe's tap-region colour in 70 % of sampled pixels of the pane's rectangle in the `ImageReader`, 0 % outside; a touch at car-display (400, 280) reached the probe at (300, 220), count 0 → 1                                                                                                                                                                                                                                                                                 |
| Generations                                   | The late "closed" of generation 1 was ignored (`staleEventsIgnored` 17 → 18); generation 2 never closed and never named the probe                                                                                                                                                                                                                                                                                                                                             |
| 20 cycles                                     | 12.1 s; afterwards 0 displays, 0 panes, 0 tasks on displays, 0 launched tasks alive                                                                                                                                                                                                                                                                                                                                                                                           |
| Turn off                                      | Mode `Off`, process gone, pane `Closed`, placeholder "App windows are off"                                                                                                                                                                                                                                                                                                                                                                                                    |
| Stopped mid-session (`pkill autobahn-appwin`) | Mode `Lost(CompanionStopped)`, pane `Failed(the companion stopped)`, placeholder "App windows need a restart", no crash                                                                                                                                                                                                                                                                                                                                                       |
| Left over after an update                     | Mode `Lost(CompanionOutdated)` naming both APK paths; the old companion ended                                                                                                                                                                                                                                                                                                                                                                                                 |

Recorded, not asserted: **screen off** (3 s): the pane went `Suspended` (autobahn's surface was destroyed), the probe
paused; **screen on**: Interactive again within 1 s, a tap counted. **Tone**: the probe in a pane played to
`BUILTIN_SPEAKER` (`outputs=[BUILTIN_SPEAKER,TELEPHONY]`; the emulator ran with `-no-audio`).

## What did not work at first (now fixed)

- `WindowManagerGlobal.getWindowManagerService()` → `IllegalStateException: ApplicationSharedMemory not initialized`
  in `app_process`: no keyboard policy, keyboard opened on display 0. Now taken from `ServiceManager.getService("window")`.
- Keyboard policy set on a thread after the launch: the keyboard went to display 0. Now set, read back, before launch.
- After `moveRootTaskToDisplay`, `InputDispatcher`: `Found window … in display 104, but it should belong to display 105`
  and `No new touched window at (264.0, 153.0) in display 105`. Fixed by a 1 px resize and back of the target display.
- Test harness: taps injected before the test window had focus were lost; the harness now waits for window focus.

## Files

`test-summary.txt` (the result line of each run, by `grep` from the run files), `device.txt`, `start*.txt` (what the
start command printed), `run*.txt` (raw `am instrument` output),
`observations.tsv` (every recorded value, by test), `logcat-autobahn-windows.txt` (logcat filtered to the two tags of
this module). No screenshot and no pixel of any app was saved; frames were analysed in memory and dropped.
