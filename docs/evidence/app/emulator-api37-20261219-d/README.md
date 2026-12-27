<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:app` on an emulator, 2026-12-19 (fourth run), with the `:car` and `:windows` suites

**Emulator (API 37, userdebug), simulated head unit, not hardware.** Nothing here ran on a phone, a tablet or a car;
the head unit is `:headunit-sim` on an in-memory link (`:car`'s debug bench) and no row exercised USB. App windows ran
with stock Clock and `:probe` only.

## Device and setup

Android 17, SDK 37, `userdebug`, `test-keys`, `Android/sdk_phone64_arm64/emu64a:17/CE2A.260420.051.A3/16571990:userdebug/test-keys`,
1280×720 with the AVD's own override 1280×530 @ 176 dpi, left as found ([`device.txt`](device.txt)).

- AVD `car-test` (not this project's), started `-read-only -no-snapshot -no-window -no-audio -no-boot-anim`, and not
  modified.
- Before the start, `adb devices` listed nothing and no emulator process was running. Boot was polled with separate
  bounded calls, and every command targeted `-s emulator-5554`.
- Installed without `-g`: the app, its test APK, `:probe`, the `:car` test APK and the `:windows` test APK. No
  permission, app-op or setting was changed through adb.
- The only other `adb shell` commands:
  - the App windows start command exactly as each package's guide displayed it (the app's from S5a's observation, the
    `:windows` test package's from `A_ModeOffTest`'s `guideCommand`);
  - read-only `pm path`, `pidof`, `logcat -d` and `run-as … cat files/it-observations.txt` (the suite's own
    observation file).
- Shut down with `adb -s emulator-5554 emu kill`. Afterwards `pgrep` found no `qemu-system-aarch64` or SDK emulator
  process, and `adb devices` listed nothing.

## What this run checks

Two app changes that only had JVM tests (`ad6357e`):

- **(a)** an app pane whose app opens another screen keeps its attempt and offers Back;
- **(b)** a declined tap shows a brief hint on the pane it came from.

It then reruns the whole app suite, plus the `:car` and `:windows` suites once each, over everything changed since
their last runs: the review fixes in `:assistant`, `:assistant-android`, `:car`, `:windows` and `:app` (commits
`585e16a` to `f42c184`).

## Results

| Suite | Result |
| --- | --- |
| App suite, existing tests (S1, S2, S2b, S3, S4, S5a, S5b, S5c, S6, S7 to S12) | **24 of 24** passed |
| App suite, new `S13_CoveredPaneAndHintTest` | **2 of 2** passed, first attempt |
| `:car` suite (`-e timingSessions 10`) | **24 tests: 22 passed, 2 skipped by design** (`TimingRunTest.oneConfiguration`, `ForeignDisplayAccessTest`) |
| `:windows` suite (A; the 15-class main run; K; J; M with `companionStartsLater`; L after reinstall) | **36 tests: 35 passed, 1 skipped by design** (`U_ForeignAppAccessTest`), after one rerun: see the two notes below |

| New flow | Result | Key evidence ([`observations.txt`](observations.txt)) |
| --- | --- | --- |
| (a) Clock covered, then Back (S13 t1) | pass | A tap on Clock's notification banner opened `com.android.settings/…Settings$AppNotificationSettingsActivity` in the pane. The slot read `covered=DENIED_SURFACE`, generation 1, state still `INTERACTIVE`. The pane showed "This app opened another screen", "System screens can't be used from here." and **Back**. A tap on Settings meanwhile added "Waiting for the app to come back. Use Back." Clock's pid stayed 3092 throughout. The pane's Back returned to `com.android.deskclock/…DeskClock` with generation 1, the same pid 3092 and the same display 8, and the banner was gone |
| (b) Driving hint (S13 t2) | pass | With the debug simulated drive `Driving`, a tap in the middle of Clock's pane was declined by `:windows`' gate: forwarded 0 → 0, declined 0 → 1. 300 ms later the pane showed `:vehicle`'s own sentence, "Using other apps is unavailable because the car is moving. It becomes available when the car is in Park.", at `Rect(733, 311 - 1253, 360)`, inside the pane `Rect(706, 282 - 1280, 530)`. It went away by itself about 4.1 s after the tap. No dialog. **Observed on the phone surface only**: the same hint on the car picture was not exercised (the test's taps go to the phone window) |

Also seen:

- **S12.** Clock's attempt number stayed 24 through all four taps (off-trip, Park, while driving, Park again). In the
  third run it rose after a tap, and the app's Clock fix is the explanation for that change. S12 still counted 3
  forwarded and 1 declined, as before.
- **S6.** Clock's pid was unchanged through the move to the car and back. 20 launches were all interactive.
- **S9.** The sensor-loss text is now `:vehicle`'s loss sentence plus the app's consequence. S9 passed with the bench
  kept off the USB car's public flows (`64a6593`).

## Notes on the `:windows` run

1. **`R_EnduranceTest.t1_wide1744x720` failed once in the main run** (`11-windows-main.txt`).
   - The failure was a frame-pacing window: "taps counted" timed out at 3 s with 15 of 30 probe touch-downs counted,
     after `:windows` had forwarded all 30.
   - `:windows`' own diagnostics, at the start of that window, list a "transition snapshot" (`NO_INPUT_CHANNEL`) above
     the probe, whose window still had the pre-resize frame `[0,0][807,475]` on an 807 × 634 display. That is the
     resize case its endurance evidence describes, where the companion holds touch-downs for at most 1.5 s.
   - The rerun of `R_EnduranceTest` alone passed 2 of 2 (`12-windows-r-rerun.txt`).
   - Not reproduced, so the cause is not established. My inference is that a resize transition outlasted that hold. The
     run's changes to `:windows` (a death-notice guard, finite-coordinate check, log text) do not touch that path.
   - This is in `:windows`; I did not change it here.
2. **`K_TurnOffTest` "Process crashed" in its first run was my error, not a defect.** I started the next phase's
   companion and `J_CompanionLostTest`'s instrumentation before K had finished. The new instrumentation force-stopped
   K's process: `ActivityManager: Killing … dev.quantumbagel.autobahn.windows.test … due to start instr` (logcat).
   - Its immediate rerun failed because J had stopped the companion ("App windows mode On" timed out;
     `15-windows-k-rerun.txt`).
   - Run alone after the guide's start command, K passed (`16-windows-k-sequential.txt`).
   - J itself ran after K's process was gone, and passed.

## Commands (in order)

```sh
adb -s emulator-5554 install -t app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5554 install -t probe/build/outputs/apk/debug/probe-debug.apk
R=dev.quantumbagel.autobahn.test/androidx.test.runner.AndroidJUnitRunner; P=dev.quantumbagel.autobahn.it
adb -s emulator-5554 shell am instrument -w -r -e class $P.S1_FirstLaunchTest,$P.S2_EditRoundTripTest $R            # 1-s1-s2.txt
adb -s emulator-5554 shell am force-stop dev.quantumbagel.autobahn
adb -s emulator-5554 shell am instrument -w -r -e class $P.S2b_RestoredAfterForceStopTest $R                        # 2-s2b.txt
adb -s emulator-5554 shell am instrument -w -r -e class $P.S3_SimulatedDriveTest,$P.S4_CarBenchTest,$P.S5a_AppWindowsOffTest $R   # 3-…
adb -s emulator-5554 shell am instrument -w -r -e class $P.S7_ProfilesTest,$P.S8_ArrangeAndFitTest,$P.S9_BenchCarTest,$P.S10_MediaAndPlacesTest,$P.S11_AppearanceTest $R  # 4-s7-s11.txt
adb -s emulator-5554 shell CLASSPATH=/data/app/~~Uv1RZG2hN9UR8co0gc-OVg==/dev.quantumbagel.autobahn-fUpMeZG_HZIdz0aHnXkkmg==/base.apk app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain   # companion-start-1.txt
adb -s emulator-5554 shell am instrument -w -r -e class $P.S13_CoveredPaneAndHintTest $R                            # 5-s13.txt
adb -s emulator-5554 shell am instrument -w -r -e class $P.S6_HandoverAndLaunchesTest,$P.S12_AppPaneGateTest $R     # 6-s6-s12.txt
adb -s emulator-5554 shell am instrument -w -r -e class $P.S5b_AppWindowsOnTest $R                                  # 7-s5b.txt (ends with Turn off)
adb -s emulator-5554 shell CLASSPATH=…same path… app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain   # companion-start-2.txt
adb -s emulator-5554 shell am instrument -w -r -e class $P.S5c_RelaunchAndLostTest $R                               # 8-s5c.txt
adb -s emulator-5554 install -r -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r -e timingSessions 10 dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner   # 9-car-suite.txt
W=dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner; Q=dev.quantumbagel.autobahn.windows
adb -s emulator-5554 install -r -t windows/build/outputs/apk/androidTest/debug/windows-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r -e class $Q.A_ModeOffTest $W                                         # 10-windows-a.txt
adb -s emulator-5554 shell CLASSPATH=/data/app/~~Q1gv8H9LA-1Xr6iC6YjOtg==/dev.quantumbagel.autobahn.windows.test-jtgfjt6_gXgWDS47_6aD7Q==/base.apk app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain   # companion-start-windows-1.txt
adb -s emulator-5554 shell am instrument -w -r -e class $Q.B_ConnectAndClockTest,$Q.C_ProbePaneTest,$Q.D_TwoPaneTest,$Q.E_PresentationTest,$Q.F_GenerationAndCyclesTest,$Q.G_ObservationsTest,$Q.N_HandoverTest,$Q.O_LaunchSeriesTest,$Q.P_DeadlineTest,$Q.Q_FirstTapStressTest,$Q.R_EnduranceTest,$Q.S_InteractionGateTest,$Q.T_TargetPolicyTest,$Q.U_ForeignAppAccessTest,$Q.W_ClockLeavesTest $W   # 11-windows-main.txt
adb -s emulator-5554 shell am instrument -w -r -e class $Q.R_EnduranceTest $W                                       # 12-windows-r-rerun.txt
adb -s emulator-5554 shell am instrument -w -r -e class $Q.K_TurnOffTest $W                                         # 13-windows-k.txt (overlapped by the next line: my error)
adb -s emulator-5554 shell CLASSPATH=…same path… app_process / …CompanionMain ; then $Q.J_CompanionLostTest           # companion-start-windows-2.txt, 14-windows-j.txt
adb -s emulator-5554 shell am instrument -w -r -e class $Q.K_TurnOffTest $W                                         # 15-windows-k-rerun.txt (no companion: failed)
adb -s emulator-5554 shell CLASSPATH=…same path… app_process / …CompanionMain ; then $Q.K_TurnOffTest                 # companion-start-windows-3.txt, 16-windows-k-sequential.txt
adb -s emulator-5554 shell am instrument -w -r -e companionStartsLater true -e class $Q.M_FirstPaneAfterConnectTest $W   # 17-windows-m.txt, in the background
adb -s emulator-5554 shell CLASSPATH=…same path… app_process / …CompanionMain                                        # after M logged READY; companion-start-windows-4.txt
adb -s emulator-5554 shell CLASSPATH=…same path… app_process / …CompanionMain                                        # companion-start-windows-5.txt
adb -s emulator-5554 install -r -t windows/build/outputs/apk/androidTest/debug/windows-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r -e class $Q.L_OutdatedCompanionTest $W                               # 18-windows-l.txt
adb -s emulator-5554 emu kill
```

(The variables are shorthand here; each command was run with the names written out.)

## Files

- `1-…` to `18-…`: raw `am instrument -r` output.
- `companion-start-*.txt`: what the companion printed at each start.
- `observations.txt`: the app suite's own observation file.
- `device.txt`: the properties above.

Not kept: logcat (it records other apps; only the lines quoted above were read) and screenshots.
