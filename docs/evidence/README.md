<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Evidence

Recorded runs, by topic, device and date. Each folder's `README.md` says what was run and what it does not show.
"Simulated" there means an emulator or our simulated car, and "verified on hardware" a real device. [TESTED.md](../TESTED.md)
sums up the results.

- [app/](app/README.md): Home, workspace and combined app, car and window suites.
- [car-link/](car-link/README.md): simulated receiver sessions, timing and reconnects.
- [windows/](windows/README.md): feasibility experiments, companion behavior and app compatibility.
- Assistant, all on the tablet on 2026-12-30: [speech for a car's microphone](assistant/tab-s11-api37-20261230/README.md), [requests by voice](assistant/tab-s11-api37-20261230-voice/README.md),
  [steps inside apps](assistant/tab-s11-api37-20261230-steps/README.md) and [places](assistant/tab-s11-api37-20261230-places/README.md).
- Assistant, on the emulator: [messages, calls and the calendar](assistant/emulator-api37-20261230-people/README.md) and [YouTube, Chrome and Maps](assistant/emulator-api37-20261230-google/README.md) (2026-12-30).
- Older assistant runs are standalone notes for the [tablet](assistant-tablet-2026-12-25.md), partly about voice modes that are gone, and the
  [emulator](assistant-emulator-2026-12-26.md).

For a new run, follow the [recording instructions](../../CONTRIBUTING.md#recording-a-test-on-a-device). Keep the
original output intact. For current test commands use [tools/check.sh](../../tools/check.sh), not historical run notes.

**Names were replaced once, on 2026-12-26.** These runs were made under an earlier package name. That name, the log tags
and file names built from it, the name of the emulator image, the name of another app on that image and the maintainer's
home folder were replaced in every file here, raw output included. Nothing else was changed: results, times and
measurements are as recorded. Checksums and installed APK paths refer to the original builds, and commit
hashes to development history from before this repository was published.
