<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Status

What has been [tested so far](#what-has-been-observed), what [blocks a release](#release-blockers), known defects, acceptance
tests and next checks. Last reviewed 2026-12-26. Requirements, their reasons and
[open questions](DECISIONS.md#open-questions) are in [DECISIONS.md](DECISIONS.md).

The archived runs used an earlier package name, since replaced in the
[recorded files](docs/evidence/README.md). For new runs, follow the header of [`tools/check.sh`](tools/check.sh). Terms such
as "simulated" are defined in [CONTRIBUTING.md](CONTRIBUTING.md#evidence-vocabulary).

## What has been observed

Autobahn hasn't run on a physical phone, in a car or on a hardware bench. The only hardware so far is one retail tablet, a Samsung
Galaxy Tab S11 (SM-X730, Android 17).

| Area                        | Best evidence                                                                                                                                                                                                                     | It does not show                                                                                                                                                                   |
| --------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| App windows, local          | **Verified on hardware** ([tablet, 12-20](docs/evidence/windows/tab-s11-api37-20261220/README.md)): Amazon Music, Moonfin and Google Maps launched 3/3, resized and ran in pairs. Shizuku, already allowed, started the companion | Touch, typing or playback in those apps. Moonfin and Maps restarted when closed and reopened. First Shizuku permission, phones, other makers, Android below 17, `FLAG_SECURE` apps |
| App windows to a car        | Same run: each app went to a **simulated** receiver and back, 2/2                                                                                                                                                                 | A real receiver, or what the encoded picture contained                                                                                                                             |
| Car encoder                 | **Verified on hardware** ([pacing, 12-20](docs/evidence/car-link/tab-s11-api37-20261220-pacing/README.md)): 1080p at 30 and 60 fps to a **simulated** receiver                                                                    | USB, a car, display or touch latency                                                                                                                                               |
| Assistant, live model       | On the tablet ([12-25](docs/evidence/assistant-tablet-2026-12-25.md)): Gemini completed five window tasks with Calculator, Clock and the probe, from **text transcripts, not audio**                                              | See [assistant limits](#live-assistant-limits)                                                                                                                                     |
| Whole app                   | **Simulated** ([emulator, 12-24](docs/evidence/app/emulator-api37-20261224/README.md)): `:app` 54 of 55 passed, `:car` 26 of 31, `:windows` 49 of 52. One `:windows` test failed; the rest were skipped by design                 | Anything about hardware                                                                                                                                                            |
| Unit tests                  | **Simulated:** `tools/check.sh --offline` passed on 2026-12-26 with 3,757 JVM tests                                                                                                                                               | No device run of the renamed build                                                                                                                                                 |
| USB and wireless projection | **Implemented but unverified**                                                                                                                                                                                                    | Neither has connected to a car                                                                                                                                                     |

On 2026-12-26, all seven tests in `S1a_FirstLaunchBlockedTest`, `S1_FirstLaunchTest`, `S2_EditRoundTripTest` and
`S22_ControlCenterTest` passed on a fresh Android 17 emulator (1280 × 800, 160 dpi). Setup blocked Home until the
companion connected. The run also covered the first layout, Talk while disabled, editing and Control Center. We dismissed
Android's first-run full-screen tutorial during setup. The earlier hardware runs predate the App windows requirement.

**Never tried with the real thing:** calls, replies and read-aloud, next-turn text from map apps, map links, music resume,
a car knob, keep-screen-on, and Autobahn as the home app. The opt-in `S28_SpatialWindowTest` (drag to place, window handles)
has no recorded run.

### Live assistant limits

- Only Gemini has been used live: `gemini-3.5-flash-lite` for tasks, `gemini-3.8-live` for voice. The default suggestion for
  new setups (Example), the Realtime protocol, and the search and places endpoints are unverified.
- The controlled live voice trials used **synthesized** speech, and replies were counted, not listened to. Real speech, cabin
  noise, echo with an audible reply, spoken interruption and car audio have no controlled test.
- During the five-task run, Android reported Autobahn's accessibility service as crashed, so the test supplied its own
  connection to the probe. The real service worked on the emulator, with intermittent binding timeouts. The probe is the
  only app that was typed into.
- Nine Talk turns on the tablet, before the latest changes, mostly missed their goal, and several replies claimed work that
  wasn't observed. A guard now catches false "page loaded" claims, but only for explicit English web requests. Those turns
  are the [baseline to retest](docs/evidence/assistant-emulator-2026-12-26.md#baseline-to-retest).
- The [live benchmark](assistant/README.md#with-a-live-model) has never been run. The scripted one (95 of 95 supported tasks)
  measures Autobahn's execution, not a model.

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

None of these has passed on a device as written. Use fixtures for repeatability, report live results separately, and never
hardcode the examples.

| Scenario         | Must happen                                                                                                                                                                                                                                                                                                |
| ---------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Clean install    | App windows setup comes first and cannot be skipped. Once the companion is connected, Home opens offline with no account. The same APK connects over USB with an authorized identity and no hidden setup, and survives ten reconnects per device pair, one after a reboot and turning App windows on again |
| App windows lost | End the companion, turn it off, update and reboot, locally and with a car display. Setup returns on the phone, the car display says to finish there, Stop works, nothing starts the companion by itself, and the layout is unchanged once it is back                                                       |
| Real windows     | Parked: Clock beside Amazon Music; switch focus, resize, swap, return Home. Both apps are real, keep their state and get the right keyboard input                                                                                                                                                          |
| Combined task    | "Put Clock next to Amazon Music and search for Twenty One Pilots without playing anything." Placement and results are right; playback stays paused                                                                                                                                                         |
| Conversation     | "Why do leaves turn red?" "Find two botanical gardens in Columbus, Ohio, open Saturday." "Which closes later?" "Put that one beside my trip." Sources, date, selection and placement are right; repeat with a tap changing the selection                                                                   |
| Personalization  | "Make the trip smaller. Save this as Weekend." The same by touch; survives an offline reboot, another display size, Undo and a missing app                                                                                                                                                                 |
| Automation       | "Open Moonfin whenever I park." Needs approval. Across Drive, a stop at a light, a sensor gap, Park and repeated Park, it fires once                                                                                                                                                                       |
| Recovery         | Interrupt the assistant, revoke a permission, kill a provider, unplug during startup, deliver a late result. No stuck microphone, wrong window, repeated action or dead rail                                                                                                                               |
| Endurance        | 100 rounds of open, resize, swap, close and restore, compact and wide. Track leaks, memory, frame pacing and failures                                                                                                                                                                                      |

## Next checks

For each run, record the build, Android version, device, prompts, codes and times, but never credentials or identifiers.

1. **Phone:** the [first real-phone test](car/README.md#first-real-phone-test-in-order), ending with a desk head unit and
   Android Auto still installed.
2. **Tablet or phone windows:** touch, keyboard, audio, Back, lock screen, a secure app and a reboot in Amazon Music, Moonfin
   and Maps.
3. **Assistant:** retest the nine-turn baseline with real speech and the real accessibility service, then the
   [device checks](assistant-android/README.md#unverified-on-a-device-and-the-checks-to-run). Live runs cost money.
4. **Parked car:** the [USB test](car/README.md#first-parked-car-test-in-order), recording gear, speed and driving-status
   messages, then the [2026 Accord wireless check](car/README.md#parked-2026-accord-wireless-check).
