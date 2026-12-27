<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Clock restarted in its pane; declined input notices: emulator, 2026-12-19

**Emulator (API 37, userdebug), simulated head unit, not hardware.** Device: [`device.txt`](device.txt).

The AVD `car-test` was started read-only and not modified, and no physical device was attached. Installed: the
`:windows` test APK and `:probe`. The companion was started with the guide's command, and nothing else changed the
device. No pixel of any app was saved.

## Full `:windows` suite

36 tests: 35 passed, 1 skipped by design (`U_ForeignAppAccessTest`). See [`full-suite/summary.txt`](full-suite/summary.txt).

## "Clock was restarted in its pane after some taps": reproduced, cause in the app

`W_ClockLeavesTest` drives stock Clock the way the app drives `AppPane`:

- It supplies a live gate provider.
- On every `AppLeft` it starts a new generation, as `app/src/main/kotlin/dev/quantumbagel/autobahn/panes/AppPaneTracker.kt`
  line 141 does: `is PaneEvent.AppLeft -> if (runtime.appLeft(pane, gen) == LeaveVerdict.RELAUNCH) runtime.request(…)`.

A tap on Clock's notification banner opens `com.android.settings/.Settings$AppNotificationSettingsActivity` inside the
pane. This was reproduced in 3 of 3 runs ([`clock/`](clock/), and in the suite).

**Under the app's rule.** The `AppLeft` (reason `DENIED_SURFACE`) led to generation 2, a new display (436 → 437) and a
fresh Clock, reproducing the reported restart.

**Under the fixed rule** (relaunch only when `reason == CLOSED`):

- Clock stayed on the same display.
- Taps meanwhile were declined with `APP_LEFT`.
- Back returned to Clock, in the same generation and on the same display.

**Not the cause** (all inside `:windows`, all checked):

- The companion's eviction never removes a task of the intended package or of a denied surface.
- No deadline retry fired, because the pane had already been confirmed.
- There was no surface loss.

## Change the app needs

In `AppPaneTracker.onEvent`, relaunch only when the app is really gone:

`is PaneEvent.AppLeft -> if (event.reason == AppLeftReason.CLOSED && runtime.appLeft(pane, gen) == LeaveVerdict.RELAUNCH)`

For `COVERED` / `DENIED_SURFACE`, do not call `runtime.appLeft` and do not request: keep the generation, and offer
Back ("Back returns to Clock"). The pane becomes `Interactive` again by itself.

## Declined input

`PaneNotice.InputDeclined(paneId, generation, input, reason, suppressed)` is now emitted on `WindowHost.notices` too,
at most one per pane per second. In the observed run, 6 taps on the Settings page produced 3 notices, 1000 and
1002 ms apart, with `suppressed` 0, 3 and 0: 6 declines in total, each counted once.
