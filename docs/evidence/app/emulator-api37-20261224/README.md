<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:app`, `:car` and `:windows` on an emulator, 2026-12-24

**Emulator (API 37, userdebug), simulated head unit, not hardware.** Nothing here ran on a phone, a tablet or a car, and no
live AI provider was used. App windows ran with stock Clock and `:probe` only, with the companion started over `adb`.

`Android/sdk_phone64_arm64/emu64a:17/CE2A.260420.051.A3/16571990:userdebug/test-keys`, emulator-5580, AVD `car-test` started
`-read-only`, 1280 × 530 at 176 dpi. `:app` at `c9d75a69`, debug APK SHA-256 `534433547031df81902a0f8cc60105671631d3d1cc43c5bc3bacf8fd85084e6b`; `:car` and
`:windows` test APKs at `96f71749` (later commits change `:app` only). `tools/check.sh --offline` passed at `c9d75a69`
with 3,237 JVM tests.

## Results

| Suite | Result |
| --- | --- |
| `:app`, S1 to S26 and `EditPaneSelectionTest`, from cleared data | **55 tests: 54 passed, 1 skipped by design** (S13 t1c, a tap into a third-party app). S10 t1 failed in the full run and passed alone, see below |
| `:car` | **31 tests: 26 passed, 5 skipped by design** |
| `:windows`, `A_ModeOffTest` and the main run | **52 tests: 49 passed, 2 skipped by design, 1 failed** (`D_TwoPaneTest`, below). J, K, L, M and the opt-in classes were not run |

New here: **S26**. One typed sentence puts Clock beside the probe, asks once whether the assistant may use the probe, and
types "Twenty One Pilots" into the probe's window on that window's own display, through the real accessibility service. The
model's answers are scripted on the device's loopback. It shows that the service sees and operates apps in App windows
displays on this Android version; it says nothing about Amazon Music, a map app, a retail phone or a real model.

## Found and fixed by this run

- A second start of autobahn in its own task (a notification, a layout shared from another app) closed autobahn (S25).
- An app or window with punctuation, accents or non-Latin letters in its name was not found by voice (S26).
- Typing a name in Save as mixed it into the suggested one (S2).
- The Backup page said "Working…" for good, and an import's preview was below everything else on it (S7).
- The buttons on the Setup page had the colour of their card.
- Reading the code beside it: Talk and a dictated reply could both open the microphone. Fixed with JVM tests; how a real
  recognizer or car behaves then is not known.

## Open

- `D_TwoPaneTest`: a tap in the instant the neighbouring window closes was not counted in 4 of 13 runs. With half a second
  between the two it was counted in 20 of 20, so the loss is momentary. The cause is not known.
- S12's first tap was not forwarded in 1 of 8 runs. Not explained.
- S10 t1 expects Back to leave Android's settings; it fails while a Settings screen from before is open under it.
- Another app's Back overlay on this image takes taps at the left edge. It was switched off for the second `:windows` run.
- S5c needs the App windows layout S5b leaves behind.

The run changed the throwaway instance only: `pm clear` of autobahn, the accessibility setting (S26 puts it back) and
`am force-stop` of autobahn and Android's settings.
