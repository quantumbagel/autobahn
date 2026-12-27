<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:app` on an emulator, 2026-12-19 (second run)

**Emulator (API 37, userdebug), simulated head unit, not hardware.** Nothing here was run on a phone, a tablet or a car.

## Device and setup

Android 17, SDK 37, userdebug, test-keys, `Android/sdk_phone64_arm64/emu64a:17/CE2A.260420.051.A3/16571990:userdebug/test-keys`,
1280×720 with the AVD's own override 1280×530 @ 176 dpi (left as found) ([`device.txt`](device.txt)). AVD `car-test`
(not this project's) started `-read-only -no-snapshot -no-window -no-audio -no-boot-anim`; no physical device was
attached; boot was polled with separate bounded calls. Installed without `-g`: the app, its test APK, `:probe` and
`:windows`' test APK. No permission, app-op or setting was changed through adb. The only feature command was the
App windows start command (`adb shell CLASSPATH=<this install's APK> app_process / …CompanionMain`, with
`-s emulator-5554`): the app's displayed command for the app's runs, and the same form with the `:windows` test
package's path for `C_ProbePaneTest`. The emulator was shut down with `adb -s emulator-5554 emu kill`; no emulator
process remained.

## What changed in the app since the first run

- Removed both workarounds: the new generation when a pane moved between the phone and the car picture, and the
  app's 8 s retry of a pane stuck in `Requested`. The car picture now binds the **same** generation (`:windows` hands
  the running app over); the phone's view that already showed the pane stays bound (it shows `:windows`' "Shown on
  another screen" and gets the app back), so the pane is never closed between hosts; a phone view that never showed
  it does not bind while the car picture exists.
- One car key (`CarKeys.of` with head-unit make and model) for per-car preferences, gear delivery and `identifyCar`;
  records under the old forms are moved once (see the commit and `CarKeyMigrationTest`).
- The failed-pane bar names the pane, `:windows`' typed `PaneFailure` and its sentence, with Retry and Restore;
  `PaneNotice.Retrying` is shown as a short notice. The Car screen page shows `GearExplanation.learnedSentence`.
- The S4 and S5b tests no longer set "Reports only on change": Automatic keeps Park on the bench by itself.

## Results

Commands as in [the first run](../emulator-api37-20261219/README.md#commands), plus
`-e class dev.quantumbagel.autobahn.it.S6_HandoverAndLaunchesTest` with the companion running.

| Run | Tests | Result | Key evidence ([`observations.txt`](observations.txt)) |
| --- | --- | --- | --- |
| `1-s1-s2` | S1 (2), S2 (1) | 3 of 3 | as before |
| `2-s2b` (after `am force-stop`) | S2b (1) | 1 of 1 | "Trip" restored in a new process; the network was not cut |
| `3-s3-s4-s5a` | S3, S4, S5a | 3 of 3 | S4, Automatic, 4 s after the last gear report: `HELD`, "…the car link is live." |
| `4-s6` | S6 a, b | 2 of 2 | (a) generation 2 on the phone, on the car and back; Clock pid **4929** all three times; notices `[HandedOver, HandedBack]`; the phone's view showed "Shown on another screen. It comes back here when that screen lets go of it." (b) **20 of 20** launches interactive (639–1176 ms), `:windows` automatic retries **0**, the app made none |
| `6-s5b` | S5b (2) | 2 of 2 | Clock beside the counter, resize, swap, car picture, Turn off → placeholder |
| `7-s5c` | S5c (1) | 1 of 1 | 5 of 5 relaunches interactive; `pkill` → "App windows need a restart" |

App suite: **12 of 12** on the final build. A first version of S6 b counted the previous launch's still-interactive
attempt before the new view had bound (one launch measured its 30 s timeout against the old state); the test now
waits until the previous attempt has ended before launching. It was a test defect, not an app one.

**`:windows` `C_ProbePaneTest`, five runs** (`c-probe-1` … `c-probe-5`): **5 of 5 passed, 3 of 3 tests each; the first
tap was lost 0 times out of 5.** The reported loss did not reproduce, so no cause could be observed from the app side.

Not kept: logcat (it records other apps), screenshots.
