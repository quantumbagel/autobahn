<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# App windows: the lost first tap, 100-cycle endurance: emulator, 2026-12-19

**Emulator (API 37, userdebug), simulated head unit, not hardware.** One `userdebug` / `test-keys` emulator image
([`device.txt`](device.txt)); the hosts are `Presentation`s on `VirtualDisplay`s the test creates (read by an
`ImageReader`), standing in for the car picture. Retail builds, manufacturer skins and real cars are untested.

AVD `car-test` (not this project's), started `-read-only -no-snapshot -no-window -no-audio -no-boot-anim`, not modified;
no physical device attached. Installed: `:probe` and the `:windows` test APK only, without `-g`. The only shell command
for a feature was the companion's start command exactly as the app's turn-on guide printed it (`A_ModeOffTest`'s
`guideCommand`), never `adb root`; it was ended through the app's Turn off (`K_TurnOffTest`). Read-only observations:
`adb shell dumpsys meminfo` (item 2), `adb shell getprop` (boot, `device.txt`); the tests themselves read `dumpsys input`
and `dumpsys window windows` through the instrumentation. No screenshot or pixel of any app was saved.

## 1. The lost first tap: reproduced, cause found, fixed

`Q_FirstTapStressTest`: the probe opened in a new pane (new display, new activity) 200 times; the moment the pane reports
`Interactive`, one tap at the probe's tap region. Two routes: **screen** (a finger injected from the test thread into the
phone window, as `C_ProbePaneTest` did) and **view** (the touch handed to the pane view as the main thread's next task,
as the car link delivers a car touch). Per tap the files record the time from `Interactive` to the touch-down, whether
the probe counted it, the dispatcher's focused window and the pane display's windows right after, a starting window,
the probe's lifecycle, and (from the second run on) the library's own `TouchReport` of the moment of injection.

| Run (files `first-tap/`) | Build | Route, delay after Interactive | Counted |
| --- | --- | --- | --- |
| `1-before-screen-early` / `-delay` | before | screen, 0 ms (0–8) / random 0–50 ms | 200 of 200 / 200 of 200 |
| `2-repro-view-early` | before | view, 0 ms (0–1) | **0 of 200** |
| `2-repro-view-delay` | before | view, 0–50 ms | **193 of 200** (missed taps 1–35 ms after Interactive) |
| `3-readiness-view-early` | input-readiness rule | view, 0 ms | 199 of 200 (#38: window still moving, frame `[14,0][542,440]`) |
| `4-final-*` | + window at rest | view and screen, 0 ms and 0–50 ms | **800 of 800** (4 × 200) |

(Two more screen-route runs of 200 and 200 on the diagnostics build, not kept, also counted 400 of 400.) The screen route
did not reproduce it because the injected finger reaches the pane one input round trip later; that is why the original
failure was seen once.

**Cause.** "Intended app on top and visible" (the old confirmation) is true while the app's **starting window** (splash,
`ty=APPLICATION_STARTING`) still covers it, while its own window is still `NOT_VISIBLE` to input, and while the opening
animation still **moves** it. A touch-down then found a target (the activity's `ActivityRecordInputSink`; the injection
reported no error) and never reached the app. In the failing view-route run, at injection the library saw a starting
window in 91 of 200 taps; for the rest the input sink or a not-yet-visible window is the likely target (an inference:
the dispatcher's state is read 100–300 ms after the injection, when it has often already changed). Ruled out: input focus (the
dispatcher had the probe focused, request `OK`, in all 400 view-route records of the reproduction), the window not being
known to the dispatcher (the probe's window was listed in every record), the event's display id and source (the same
code path for landing and lost taps).

**Fix** (`TouchDiagnostics`, `CompanionServer.poll`): the companion confirms the app only when `dumpsys input` (read as the
shell user, only until each new top activity is ready) lists its window as touchable, no starting window is on the
display, and the window is at rest (its frame is the whole display, or unchanged since the previous look). This held a
pane back in 196 of 200 launches, by a median 529 ms (p95 800, max 1060) after the first not-ready report: reasons
"not visible to input yet" 91, "starting window" 83, "no window listed" 21, "still moving" 1. If the text cannot be read,
the old rule applies and the companion logs it. **Every pane now reports its first touch**: `PaneNotice.FirstTouch`
with a `TouchReport` (delivered, ms after Interactive, task focused and running, the dispatcher's focused window and last
focus request, the app window's input state and frame, a starting window) and `problem()`, also logged.

## 2. Endurance: 100 + 100 cycles, 0 failures

`R_EnduranceTest` (files `endurance/`), with `-e enduranceCycles 100`. Hosts: **wide** 1744 × 720 at 240 dpi (panes 807 ×
634) and **compact** 800 × 480 at 160 dpi, i.e. 800 × 480 dp (panes 370 × 440). Two panes, Clock and the probe. A cycle:
open both, shorten the probe's pane, swap the two rectangles, close Clock's pane, restore it as a new generation, close
both. Every 10 cycles: the companion's counts, this process's memory, a frame-pacing window (the probe tapped 30 times at
10 per second through the presentation; gaps between frames reaching the host display), and `dumpsys meminfo` of the
hosted apps, `system_server` and the companion (observation only).

**Final run (`3-final`): wide 100 cycles in 251 s, compact 100 in 233 s; failures 0, automatic retries 0, on both.**
Displays 0, panes 0, tasks on displays 0, launched tasks alive 0, events dropped 0 at every checkpoint and at the end.
All 22 pacing windows counted 30 of 30 taps. Full table: [`3-final-table.md`](endurance/3-final-table.md).

| Measure (cycle 1 → 100) | Wide | Compact | Reading |
| --- | --- | --- | --- |
| Test process PSS | 52 456 → 53 696 kB (cycle 20: 53 046) | 54 727 → 54 925 kB (range 54 550–55 698) | wide **slowly growing**, +650 kB over cycles 20–100 (≈ 8 kB a cycle); compact **flat and noisy** |
| Native heap | 17 448 → 17 585 kB (17 568 at cycle 30) | 18 048 → 17 730 kB | **flat** after cycle 30 |
| Java heap | 3 582 → 3 790 kB (3 582–3 790) | 3 839 → 3 814 kB (3 650–3 839) | **noisy**, no trend |
| probe / Clock / companion PSS | 41.7–43.5 MB / 31.2–31.4 MB / 64.1–66.0 MB | 41.8–43.8 MB / 27.1–31.2 MB / 64.0–66.4 MB | **flat** (a "n/a" is a process not running at that moment) |
| `system_server` PSS | 244–261 MB | 241–259 MB | **noisy**, no trend |
| Frame gaps, median / p95 | 20–34 ms / 69–88 ms | 17–31 ms / 67–85 ms | steady over the run |

No threshold is asserted for memory. The wide PSS growth is small and steady; part of it is plausibly the test's own
bookkeeping (it keeps every pane event and notice of the run, about 2 000 per host, for the failure count). That is an
inference, not measured; nothing in `:windows`' own bookkeeping grows (sessions, ownership entries and generation gates
are removed on close, which the display and task counts at 0 confirm on the companion's side).

**What the endurance run found first, and what was fixed:**

- **A tap right after a resize was lost** (1 of 30 in each trial; `0-resize-trial-logcat.txt`). For about 100 ms after
  a pane's display is resized, API 37 lists "transition snapshot" windows without an input channel above the app, whose
  window keeps its old frame (`TouchDiagnosticsTest` has the real excerpt). The companion now holds a touch-down after a
  resize until no snapshot is listed and the app's window has the new size (at most 1.5 s; the gesture's other one-way
  calls queue behind it). In the last two runs (`2-…`, `3-…`) it held 27 touch-downs for 45–173 ms and never ran out.
- **Two touch-downs with no window at all** (`1-run-wide-failed`, cycle 10: "touch not delivered … no window took it"
  while a resize transition ended). A touch-down that no window took reached nobody, so the companion now re-sends it,
  for at most 1.5 s. It was not needed in the 200 cycles afterwards.
- `2-run-compact-failed` (cycle 30): the probe's own state store keeps the last write, and the previous cycle's activity,
  being destroyed, wrote after the new one: a test-side wait, now keyed to the new display after a size change.
- `PaneSession`: the companion's "closed" event after a deadline failure no longer turns `Failed` into `Closed` (a test
  saw the failure reason replaced).

## 3. Full `:windows` instrumented suite: 27 tests, 27 passed

`suite/` (`test-summary.txt`, `run1`–`run6`, `start*.txt`, `observations.tsv`, `logcat-autobahn-windows.txt`,
`commands.txt` with every adb command and the real APK path). The 24 tests of before plus `Q_FirstTapStressTest` (20
taps in the suite: 20 counted) and `R_EnduranceTest` (2 hosts, 10 cycles in the suite: 0 failures). JVM: 62 tests, all
passed.

## Commands

`endurance/3-final-commands.txt` and `suite/commands.txt` list the adb commands as run. The first-tap runs:

```sh
adb -s emulator-5554 shell am instrument -w -r -e firstTapCount 200 [-e firstTapRoute screen] [-e firstTapDelayMaxMs 50] -e class dev.quantumbagel.autobahn.windows.Q_FirstTapStressTest dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 shell am instrument -w -r -e enduranceCycles 100 -e class dev.quantumbagel.autobahn.windows.R_EnduranceTest dev.quantumbagel.autobahn.windows.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5554 shell dumpsys meminfo <dev.quantumbagel.autobahn.probe | com.android.deskclock | system_server | autobahn-appwin>   # at every checkpoint
```

(Before the route argument existed, runs `1-…` and `2-…` used the screen and view routes respectively; the default is
now `view`.)
