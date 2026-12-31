<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Android 12 to 16, version by version: emulator, 2026-12-31

**Emulators (plain AOSP images, arm64, userdebug), a simulated car, a stand-in for the AI service. Not hardware.** Until then everything had only run on 17. Release builds signed with a throwaway key, and the debug build where a stand-in or
the simulated car was needed: `45aa1e1f` at first, then newer states with the fixes below. Commands in [commands.txt](commands.txt), log lines in [log.txt](log.txt), the device tests in [suites.txt](suites.txt). Pictures were looked at and aren't kept, because they show other apps.

## Results

| | 12, 12L | 13 | 14 | 15 | 16 |
| --- | --- | --- | --- | --- | --- |
| Clean install, setup, the helper connects | Yes | Yes | Yes | Yes | Yes |
| Two apps side by side | **No, none opens** | Yes | Yes | Yes | Yes |
| Touch in both, Back, the line between them | | Yes | Yes | Yes | Yes |
| Typing | | Yes, fixed | Yes, fixed | Yes | Yes |
| A second set; restart, helper again, everything there | | Yes | Yes | Yes | Yes |
| Assistant: an app beside another | | Yes | Yes | Yes | Yes |
| Assistant: writes into an app's window | | Yes (`S26`) | Yes, by hand | Yes (`S26`) | Yes (`S26`) |
| A reminder, screen off | | Rang to the second | Rang | Rang | Rang |
| Notification access by touch; a message of another app | | Yes | Yes | Yes | Yes |
| Car | | Yes | Yes | Yes | Yes |
| Window suite, 26 tests, 2 skipped on purpose | | All but one | All but one | All | All; one failed once in four runs |
| Android's compositor, openings of a window | | **1 crash in 276** | None in 239 | None in 183 | None in 244 |
| Switched off there | | Apps going on behind the lock, which isn't offered anyway | The same | Nothing | Nothing |

"Two apps": Clock and Files, opened by touch after a clean install, with the helper started by the README's command. "Typing": six letters on the on-screen keyboard in Files' window. "Assistant": a request typed into Talk; the stand-in answers with
one tool call, everything after that is real. "Car": Clock's window goes to the simulated car's display and back without restarting (`S6`). Window suite: 11 classes of `:windows`' device tests.

## Why not 12 and 12L

The shell user has `ADD_TRUSTED_DISPLAY` only from 13 on. The helper connected, the first question came, and then every app said "Couldn't start this app". A small program made a display without that right instead: an app runs on it and takes touches, but
Android refuses it the keyboard, and a tap on its search field opened the keyboard on the phone's own screen. In a car, with the phone away, nobody could type. So the APK's minimum is Android 13 now.

## What was wrong from 13 on, and is fixed

- **The on-screen keyboard closed after every letter,** on 13 and 14. On 15 it stayed, but one letter of six was lost. On 17 all six arrived. Android has one keyboard for all displays, and a finger on a key is first a touch on Autobahn's window, which took the focus. `OneFocus`.
- **On 13 a window said it was ready before the app had one,** because a new display isn't listed at all until then. Taps in that moment were lost. `TouchDiagnostics.readiness`, held by `LockRuleTest`. Of six failures in the window suite five went away with it; the sixth is the probe's (below).
- **On 14 Autobahn wasn't in Android's accessibility settings** after "use apps" was turned on, until something else was installed or the phone restarted. 13 has the same gap in its source. With the fix it's listed on both. `AssistedControlService.offer`.
- **Without a speech recognizer, Talk in the car said that the car's microphone needs Android 13,** on every version. Now it says what is missing.

## Open: Android's compositor

Once in 276 openings of a window, Android 13's SurfaceFlinger aborted with `You can't generate a SkSurface for a read-only texture`, 0.6 s after an ordinary opening. The screen restarted, as after a crash of Android, and the helper had to be started again.
It didn't happen on 14, 15 and 16, but their source has the same code. From 15 on there is a repair, `renderable_buffer_usage`, which is off in these images and in 17's. [Earlier runs on 17](../../windows/emulator-api37-20261230-lock-release/README.md#with-the-switch-on-the-lock-screen-got-stuck) made about 2,300 such displays, and it isn't mentioned there. The emulator was busy, so the rate says little about a phone.

## Not shown

- A phone of any version, or a manufacturer's Android. Shizuku. Google's apps and speech recognition: these images have neither.
- `S4` and one of `S9`'s two tests can't pass on 13: the test runner reads an old copy of the screen there, because it can only clear it from 14 on. Both pass on 17. On 13, `S4`'s notes show the car's tap, keys, Talk and driving working; one tap of four was lost, unexplained.
- One of three hand-over tests failed once in four runs on 16 (the app took over 20 s to come back in the car's picture). Not explained.
- 14 to 16 ran on states up to `1e54d2df`, 13 at the end again on `95e7947d` with the fixes. What came after that ran on no version.
- 16's image hides the on-screen keyboard because the emulator has a keyboard of its own; `show_ime_with_hard_keyboard` was set to 1 for typing.
- In `C_ProbePaneTest`, the probe doesn't notice on 13 and 14 that the keyboard is up. It was, in the right window.
- `S26` failed on 17 in two of five runs, with and without these changes, at switching the service on. It can't run on 14: the test runner's own connection switches accessibility services off there. The same was done by hand.
- The emulator's graphics library crashed three times on 13 when an app was uninstalled. Android and Autobahn had no part in that.
