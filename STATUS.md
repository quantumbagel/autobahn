<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Status

What's left before a release. [docs/TESTED.md](docs/TESTED.md) shows what has been tested and where,
[docs/DEVICE_CHECKS.md](docs/DEVICE_CHECKS.md) has the steps for real devices, and [DECISIONS.md](DECISIONS.md) has the open
questions.

## Release blockers

1. **Projection identity:** a production car needs a certificate and key it accepts, and we don't have a pair we can ship.
   The self-signed certificate the app can make only suits receivers that accept it, and none has been tried.
2. **Hardware:** no phone or car has been tested, and none of the acceptance tests below has passed.
3. **App stores:** we don't know whether they'd accept accessibility control or a companion started through developer
   tools. Autobahn can't be used without the companion because an ordinary app can't have third-party windows
   ([why](docs/COMPATIBILITY.md)).
4. **License notices:** the license texts of our dependencies aren't bundled yet
   ([THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)), and we haven't checked the licenses of all the projects the
   protocol ids came from ([link](link/PROVENANCE.md#open-items)).
5. **Security contact:** there's no private channel for reports.

## Known defects and gaps

- `CredentialVault` seals keys without associated data, so someone with write access to the app's private files could swap
  them. Fixing it needs a format change and a migration.
- `D_TwoPaneTest`: a tap just as the neighboring window closed was lost in 4 of 13 runs. Cause unknown.
- `S12`: the first tap was not forwarded in 1 of 8 runs. `R_EnduranceTest` (wide) once counted 15 of 30 taps, then passed
  twice alone. Neither is explained.
- Restoring a layout with the network actually off hasn't been tested.

## Acceptance tests

A release has to pass these on real devices. Use fixtures for repeatability, report live results separately, and never
hardcode the examples.

| Scenario         | Must happen                                                                                                                                                                                                                                                                                                |
| ---------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Clean install    | App windows setup comes first and cannot be skipped. Once the companion is connected, Home opens offline with no account. The same APK connects over USB with a certificate the car accepts and no hidden setup, and survives ten reconnects per device pair, one after a reboot and turning App windows on again |
| App windows lost | End the companion, turn it off, update and reboot, locally and with a car display. Setup returns on the phone, the car display says to finish there, Stop works, nothing starts the companion in the background or after Turn off, the setup page starts it again once Shizuku is ready, and the layout is unchanged once it is back |
| Real windows     | Parked: Clock beside Amazon Music; switch focus, resize, swap, return Home. Both apps are real, keep their state and get the right keyboard input                                                                                                                                                          |
| Combined task    | "Put Clock next to Amazon Music and search for Twenty One Pilots without playing anything." Placement and results are right; playback stays paused                                                                                                                                                         |
| Conversation     | "Why do leaves turn red?" "Find two botanical gardens in Columbus, Ohio, open Saturday." "Which closes later?" "Put that one beside my trip." Sources, date, selection and placement are right; repeat with a tap changing the selection                                                                   |
| Personalization  | "Make the trip smaller. Save this as Weekend." The same by touch; survives an offline reboot, another display size, Undo and a missing app                                                                                                                                                                 |
| Automation       | "Open Moonfin whenever I park." Needs approval. Across Drive, a stop at a light, a sensor gap, Park and repeated Park, it fires once                                                                                                                                                                       |
| Recovery         | Interrupt the assistant, revoke a permission, kill a provider, unplug during startup, deliver a late result. No stuck microphone, wrong window, repeated action or dead rail                                                                                                                               |
| Endurance        | 100 rounds of open, resize, swap, close and restore, compact and wide. Track leaks, memory, frame pacing and failures                                                                                                                                                                                      |
