<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# App windows hardening after the security and safety reviews: emulator, 2026-12-19

**Emulator (API 37, userdebug), simulated head unit, not hardware.** One `userdebug` / `test-keys` emulator image
([`device.txt`](device.txt)). The car picture is stood in for by `Presentation`s on `VirtualDisplay`s that the test
makes. Retail builds, manufacturer skins and real cars are untested.

AVD `car-test` (not this project's) was started `-read-only -no-snapshot -no-window -no-audio -no-boot-anim` and not
modified; no physical device was attached. Installed: `:probe`, the `:windows` test APK and the `:car` test APK, without
`-g`. The only shell command used for a feature was the companion's start command, exactly as the app's turn-on guide
printed it (`A_ModeOffTest`'s `guideCommand`), never `adb root`. The one other device-changing command, used for item 8
only, was `adb shell locksettings set-pin 1234` and then `adb shell locksettings clear --old 1234`; the AVD is
read-only, so nothing persists. The tests themselves turn the screen off and on (`input keyevent`), read
`dumpsys input` / `dumpsys window windows`, and (unlock step only) run `wm dismiss-keyguard`, all through the
instrumentation, as in earlier evidence. No screenshot or pixel of any app was saved: pane images are hashed in memory.
Commands: [`commands.txt`](commands.txt) and [`full-suite/commands.txt`](full-suite/commands.txt).

## Full suite (final build)

**34 tests: 33 passed, 1 skipped by design** ([`full-suite/summary.txt`](full-suite/summary.txt)). The skip is
`U_ForeignAppAccessTest`, which only runs paired with `:car`'s `ForeignDisplayAccessTest` (below).
`V_LockScreenObservationTest` is run by hand (item 8) and is not part of the suite sequence. The suite includes
`O_LaunchSeriesTest` (probe 40 of 40, Clock 20 of 20 interactive on the first attempt), `Q_FirstTapStressTest` (20 of
20), and `R_EnduranceTest` at 10 cycles per size (0 failures, 0 displays and 0 tasks left). JVM: `:windows` 73 tests,
0 failed ([`jvm-counts.txt`](jvm-counts.txt)).

## Item 3: touch gating was cached (safety M3). Confirmed and fixed

`AppPaneView.interactionAllowed` used to default to `true` and was read from a copy refreshed on recomposition. Now:
input is **denied until the caller sets it**. `AppPane(interactionAllowedProvider = { … })` or
`AppPaneView.interactionPolicy` is asked at every forwarded touch event, at Back and at a key-focus request, and once a
frame while a gesture is forwarded. `S_InteractionGateTest` ([`gate-and-policy/S_InteractionGateTest.txt`](gate-and-policy/S_InteractionGateTest.txt)), 3 of 3:

- Flipped false mid-drag: the probe got `ACTION_CANCEL` 52–68 ms later. This was measured from the test thread and
  includes the probe's state polling. After the cancel, no move or lift arrived.
- While denied, 5 taps never arrived (all 5 were declined by the view), and Back and focus were declined
  (`PaneNotice.InputDeclined`).
- With the provider set back to true, the next tap counted, with no recomposition in between.

## Item 4: the companion opened anything (security M1, L2). Confirmed and fixed

`TargetPolicy` is enforced in the companion. On this emulator the deny list resolved at start to:
`android, com.android.credentialmanager, com.android.devicelockcontroller, com.android.managedprovisioning,
com.android.packageinstaller, com.android.permissioncontroller, com.android.settings, com.android.systemui,
com.google.android.packageinstaller, com.google.android.permissioncontroller` and autobahn itself.

The first resolution went through a signature permission and also matched `com.android.phone`, `com.android.launcher3`
and other platform packages. That was too broad, so system UI and the credential selector are now taken from the
framework's configuration.

`T_TargetPolicyTest`, 3 of 3:

- Settings, both permission controllers, the package installer, system UI and autobahn itself were refused with
  `DENIED_SURFACE`. A class that does not exist, and a class that is not an activity (the probe's provider), were
  refused with `NOT_FOUND`.
- Each refused pane ended `Failed(REQUEST_FAILED)` with no display and no task made, and was counted.
- The probe still opened.

`B_ConnectAndClockTest.t3` exercises the case where Clock itself opens a denied surface: Clock's button opened
Settings' notification page inside the pane. The pane reported `AppLeft` and stopped forwarding. In the first build the
companion also refused **Back**, so the user could not leave (run [`without-public/run2-main.txt`](without-public/run2-main.txt), B t3). That was my
error. Back is now always let through, and the test passes.

## Item 5: pane displays are `PUBLIC` (security M2). Confirmed; `PUBLIC` is needed, mitigated

`:probe` was not changed for this check, so the unrelated app is `:car`'s test APK (uid 10159), a different uid from
the app the companion serves (10157). While `U_ForeignAppAccessTest` held the probe in a pane,
`ForeignDisplayAccessTest` tried the pane's display ([`foreign-app/`](foreign-app/)):

| Build | Unrelated app sees the display | `startActivity` + `setLaunchDisplayId` | `Presentation` on it | Keyboard in a pane |
| --- | --- | --- | --- | --- |
| before (`PUBLIC`) | yes, `autobahn-pane-61`, flags 0xc80 | **launched**: its activity showed in the pane (`AppLeft`) | refused (`InvalidDisplayException`) | yes |
| without `PUBLIC` | no (`getDisplay` null) | refused: `SecurityException: Permission Denial … with launchDisplayId` | no display object | **no** |
| final (`PUBLIC` + eviction) | yes | launched, then **evicted by the companion 131 ms later** (`FOREIGN_TASK`) | refused | yes |

Without `PUBLIC`, launch, frames, touch and the handover worked, but the keyboard did not. The probe's field got
focus (`imeFocus=true imeActive=true imeVisible=false`), and the input method's show request failed in the system
(`ImeTracker … onFailed at PHASE_SERVER_SET_REMOTE_TARGET_IME_VISIBILITY`,
[`without-public/C_ProbePaneTest-t3-ImeTracker.txt`](without-public/C_ProbePaneTest-t3-ImeTracker.txt)). The input
method is another app's window, and it cannot go on a private display. In that run `N_HandoverTest.t1` also failed
once: after the hand-back the probe was not interactive on the phone within 20 s. It then passed 3 of 3 alone
([`without-public/N_HandoverTest-rerun.txt`](without-public/N_HandoverTest-rerun.txt)). That failure was not reproduced
and is moot for the final build, which passed N 3 of 3 in the suite.

So `PUBLIC` stays, and the companion now removes any task on its displays whose app no pane intends. It does not remove
the hosted app's own task, nor a denied surface that the hosted app opened. Remaining exposure in the final build:

- A foreign activity is visible in the pane for about one poll (131 ms here) before it is evicted.
- A foreign **window** without a task is not covered. The `Presentation` attempt was refused by Android; an overlay
  (`SYSTEM_ALERT_WINDOW`) was not tried, because this run did not grant permissions.

## Item 6: stale companion (security L6). Confirmed and fixed

The companion now checks every second that the installed app is still the APK it started from (`InstallCheck`:
`sourceDir`, uid, signer). After `adb install -r` of the test APK it logged `stopping: dev.quantumbagel.autobahn.windows.test
was updated or reinstalled (its APK moved)`, about a second after the install, with the app not opened. In the suite,
`L_OutdatedCompanionTest` now checks exactly this: companion gone, mode `Off`.

## Item 8: lock screen with App windows (observation only; no policy changed)

The PIN was set with `locksettings set-pin 1234` (output "Pin set to '1234'") and cleared afterwards ("Lock credential
cleared"). Each run starts unlocked, turns the screen off for 3 s, then on at the keyguard (`keyguardLocked=true
deviceLocked=true`).

- **Taps** are handed to the pane view directly, the way car touches arrive. A real finger on the phone would hit the
  keyguard.
- **Frames** are distinct pane images in 8 samples over 2 s while the probe is tapped 4 times, plus the car stand-in
  display's output frames.
- **Keyboard** means a tap on the probe's text field followed by `imeVisible`.

Files: [`lock-screen/`](lock-screen/).

| Display flags (companion) | Host | Screen off | At the keyguard | Fresh launch while locked |
| --- | --- | --- | --- | --- |
| committed set (no `ALWAYS_UNLOCKED`) | activity window | panes `Suspended`, no frames, taps 0/4 (declined), no keyboard | same | stays `Requested` (12 s observed) |
| committed set | `Presentation` (car stand-in) | probe paused; no frames (output +0); taps 0/4 (forwarded, not counted); no keyboard | same | `FrameSeen` in 0.34 s, never confirmed; retried at 10.2 s, `FrameSeen` again; never interactive |
| + `ALWAYS_UNLOCKED` (temporary build) | both | identical to the row above | identical | identical |
| + `ALWAYS_UNLOCKED` + `OWN_DISPLAY_GROUP` (temporary build) | activity window | as the committed set | as the committed set | stays `Requested` |
| + `ALWAYS_UNLOCKED` + `OWN_DISPLAY_GROUP` (temporary build) | `Presentation` | as the committed set | **probe resumed; frames 8/8, output +14; taps 4/4 counted; keyboard shown** | **interactive in 0.78 s** |

Unlocked, every configuration showed frames (probe 7/8, output +21–24), took 4 of 4 taps and showed the keyboard.

**Flag notes.**

- The shell may request both hidden flags; no `SecurityException` was raised.
- `ALWAYS_UNLOCKED` alone was **not applied**: the pane display's flags stayed 0xc80.
- With `OWN_DISPLAY_GROUP` as well, both flags were applied (0xf80).
- The temporary builds were never committed. The committed flag set is `PUBLIC | OWN_CONTENT_ONLY | TRUSTED |
  SUPPORTS_TOUCH | DESTROY_CONTENT_ON_REMOVAL | TOUCH_FEEDBACK_DISABLED | OWN_FOCUS`.

**What this means.**

- With the committed flags, an app in a pane on this emulator **stops drawing and taking input while the phone is
  locked**, in both hosts, and a pane opened while locked never becomes usable. The apps were also inaccessible from
  the car display until the phone was unlocked. The car picture's own output stopped too.
- That last point is about the test's stand-in display (`OWN_CONTENT_ONLY`). It does not tell what `:car`'s real
  display does under a PIN, which `:car`'s README lists as unknown.
- Adding `ALWAYS_UNLOCKED | OWN_DISPLAY_GROUP` to the pane displays would make the apps fully usable at the keyguard
  from the car picture: frames, taps, keyboard, and fresh launches.
- Observed on one emulator image only.
