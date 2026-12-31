<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Window-hosting runs

The [feasibility experiments](emulator-api37-20261217/README.md) compare ordinary launches with instrumentation.
They use `:labs`, a module that is only in the git history now, not the production companion. To read those JSON files without modifying
them, run this from the repository root:

```sh
python3 docs/evidence/windows/summarize.py docs/evidence/windows/emulator-api37-20261217/labs-*.json
```

For [`:windows`](../../../windows/README.md), start with the run that matches the question. A run can have separate
subfolders for individual test groups; its README explains how they fit together.

- [App windows setup and operation](emulator-api37-20261219-app-windows/README.md)
- [Clock restarts and declined input](emulator-api37-20261219-clock-and-declines/README.md)
- [First tap and endurance](emulator-api37-20261219-endurance/README.md)
- [Handover and deadlines](emulator-api37-20261219-fixes/README.md)
- [Caller, lock-screen and interaction checks](emulator-api37-20261219-hardening/README.md)
- [Apps in the simulated car behind a PIN](emulator-api37-20261230-locked/README.md)
- [Cars allowed while the phone is locked](emulator-api37-20261230-known-cars/README.md)
- [The phone's lock and the car, before 0.1.0](emulator-api37-20261230-lock-release/README.md)
- [Tablet app compatibility](tab-s11-api37-20261220/README.md)

See [Compatibility](../../COMPATIBILITY.md) for interpretation and [TESTED.md](../../TESTED.md) for coverage.
