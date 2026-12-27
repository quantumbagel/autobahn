<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# :vehicle

Read-only vehicle signals, the driving policy, the expression language and approved local automations. Pure Kotlin/JVM: no
Android, and the only dependencies are coroutines and kotlinx-serialization-json. Run the tests with
`./gradlew --offline :vehicle:test`. Everything runs on an injected clock; nothing sleeps.

## Package map (`dev.quantumbagel.autobahn.vehicle`)

| Package | What it holds |
| --- | --- |
| `time` | `VehicleClock` (the only "now"), `ManualClock`, `MonotonicClock`. |
| `signals` | `SignalDescriptor`/`SignalRegistry`, `SignalStore` (ages samples on read), `SignalReading` (value, unit, source, observation time, age), `SyntheticSignalSource`. Unknown is `SignalValue.Unknown(reason)`, never a number. |
| `signals` | `Units`, `UnitSystem`: formats values for display (metric, US or UK, in the locale's numbers) and converts the engine's sentences and conditions (`Units.say`). Display only: signals, rules and stored data keep their own units. |
| `policy` | `LinkState`/`LinkEvent`, `DrivingPolicy.decide` (pure), `DrivingDecision`, `CapabilityPolicy`, `DrivingMonitor` (recheck, subscribe, `guarded`). |
| `expr` | The condition language: parser, checker, three-valued evaluator, `ExprNames.of(registry)`. |
| `automation` | `AutomationRule`, `AutomationEngine`, `ActionExecutor` (+ `RecordingActionExecutor`), `RunLedger` (in-memory, file), explanations, previews. |
| `replay` | `Timeline` text format, `ReplaySession` (builds its own store, monitor, engine and clock), `TimelinePlayer` (replays into objects you already have), `DryRun`. |

## The Park rule

A decision is `VerifiedPark`, `OffTrip`, `Driving` or `Unknown`, and **`Unknown` never counts as Park**. Displays and
automations use the decision; it doesn't restrict anything you ask for ([driving policy](../DECISIONS.md#driving-state)).
`CapabilityPolicy.permits` answers yes in every state, and only automation actions approved as `VERIFIED_PARK_ONLY` wait for
`VerifiedPark`.

Only fresh readings count: 2 s for speed, gear, parking brake and the head unit's restriction flag. Contrary evidence is
accepted from any source, positive evidence only from a trusted one. The first match wins.

| # | Link | Fresh evidence | Decision |
| --- | --- | --- | --- |
| 1 | no session | (signals ignored) | `OffTrip` |
| 2 | dropped | speed > 0, restriction flag on, or gear not Park | `Driving` |
| 3 | dropped | anything else | `Unknown(LINK_LOST)` - never Park |
| 4 | connected | speed > 0 (any source) | `Driving(SPEED_ABOVE_ZERO)` |
| 5 | connected | head unit says driving-restricted | `Driving(CAR_RESTRICTS)` |
| 6 | connected | any gear other than Park (any source) | `Driving(GEAR_NOT_PARK)` |
| 7 | connected | trusted gear = Park **received after any movement** (below), fresh **or held** (on-change or undetermined car; see below) | `VerifiedPark(TRUSTED_GEAR_PARK)` |
| 8 | connected | trusted source says gear **not reported**, and trusted brake on and trusted speed = 0 (brake and speed received after any movement) | `VerifiedPark(TRUSTED_BRAKE_AND_ZERO_SPEED)` |
| 9 | connected | nothing usable | `Unknown(NO_FRESH_DATA)` |
| 10 | connected | speed = 0 without 7 or 8 (a stop at a light) | `Unknown(ZERO_SPEED_ONLY)` |
| 11 | connected | anything else (e.g. Park only from an untrusted source) | `Unknown(NO_TRUSTED_PARK_EVIDENCE)` |
| 12 | connected | **the sensor channel is lost** (checked after rows 4-6, before 7: nothing the car said counts) | `Unknown(SENSORS_LOST)` |

**Park evidence must be newer than any movement (rows 7 and 8).** The monitor latches the receipt time of the latest movement
evidence: speed above zero, the restriction flag on, or a gear other than Park. It counts evidence from any source, even if
it was processed late or a newer reading has already replaced it in the store. A Park report (or the brake path's brake and
speed) counts only if it was received **strictly after** that time and **in the current connection**.

The latch never goes down and is never reset. Once movement contradicts a Park report, that report stays invalid even after
the movement reading ages out: the car must report Park again. A Park report and a speed above zero in the same batch (one
receipt time) aren't Park. A Park report older than 2 s counts only for a car that isn't known to repeat its gear, under the
conditions in [Gear delivery](#gear-delivery-periodic-cars-on-change-cars-and-what-held-means).

Missing gear, stale data and zero speed never establish Park, alone or together. Row 8 needs an explicit, fresh "not reported"
from a trusted source, and a missing or stale gear isn't that.

A link drop leaves `LinkState.Lost`. Only an explicit `SurfaceReleased` event reaches `NoCar` (`OffTrip`), never silence or a
timeout. A new session id clears the store. Call `monitor.recheck()` right before acting. `onBecameRestricted` and
`guarded { }` follow `CapabilityPolicy`, so today they never cancel anything.

## Codes and sentences (public contract)

Every answer has a **stable code** for code, logs, tool results and tests, and a **sentence** to show people. Branch on the
code. Never parse the sentences; they can be reworded between releases.

| Thing | Code | Sentence to show |
| --- | --- | --- |
| Capability | `Capability.wire` (`text_entry`) | `Capability.label`, `Capability.availability` ("Edit your layout any time.") |
| Driving decision | `DrivingDecision.code.wire` (`driving_speed`) | `DrivingDecision.sentence`, a short status ("Driving", "Parked", "Can't confirm Park. Speed is zero.") |
| A capability under a decision | both of the above | `Permission.Denied.userMessage`, `CapabilityAnswer.message` ("You can edit your layout." in every state) |
| Automation explanation reason | `Reason.code.wire` (`cooldown_active`) | `Reason.text` ("Waiting. You haven't driven yet."), short enough to read aloud |

`CapabilityPolicy` never denies anything today, but the denial types and codes are still there. `Permission.Denied.reason` is
the older developer string and begins with the enum name, so show `userMessage` instead.

**The codes are part of the public contract**: `DecisionCode`, `ReasonCode` and `Capability.wire` names are never renamed or
reused, though new ones may be added. Tests pin them, and another test checks that no user-facing sentence contains an enum
constant name or a snake-case identifier.

## Asking "may I?" from another module (the adapter)

`:vehicle` and `:core` don't depend on each other, so a module that sees both needs an adapter. Pick one of these:

- `monitor.capabilityAnswer(cap)` re-evaluates the driving policy now. It returns the decision, whether the capability is
  allowed, the stable `code` and a `message` sentence.
- `monitor.gate(cap)` is the same thing as a function you can keep.
- `capabilityGate(cap) { monitor }` looks the monitor up on every call, for a host that swaps the active monitor.

An adapter for `:core`'s `DrivingCheck` looks like this:

```kotlin
fun drivingCheck(monitor: () -> DrivingMonitor) = DrivingCheck { q ->
    val capability = if (q.kind == EditKind.DETAILED) Capability.DETAILED_LAYOUT_EDITING
        else if (q.newAppPackages.isNotEmpty()) Capability.ARBITRARY_APP_INTERACTION
        else if (q.newDistractingTiles.isNotEmpty()) Capability.DISTRACTING_TILES else Capability.GLANCEABLE_TILES
    monitor().capabilityAnswer(capability).let { if (it.allowed) DrivingVerdict.Allowed else DrivingVerdict.Restricted(it.message) }
}
```

This snippet isn't compiled here, because neither module can see the other.

## Gear delivery: periodic cars, on-change cars, and what "held" means

Some cars send the gear **once, when it changes**, and never at connect. Our notes record this for the 2023 Honda
Accord. With a 2 s freshness window, verified Park would lapse 2 s after shifting into Park. Other cars repeat the gear.
Autobahn works out which kind a car is and keeps a trusted Park report only for the first kind.

The default is **automatic**. A car that isn't known to repeat its gear (an _undetermined_ car) keeps a trusted Park report
under the conditions below, and stops as soon as it's seen repeating its gear. The hold needs the caller to report the link
alive (`onLinkAlive`, below) **and** the car's own speed or driving status to keep arriving, at least every 10 s by default.
Keepalives alone never keep Park. Cars set to `periodic`, and cars seen repeating their gear, get the strict 2 s.

### Which mode a car is in (resolution order)

`GearDeliveryResolver.resolve(carKey, ...)`, first match wins:

1. **A per-car setting** that is not automatic (`resolver.setSetting(carKey, GearDeliverySetting.PERIODIC | ON_CHANGE)`),
   else an explicit profile entry (`VehicleProfile.withPeriodicGear()` / `withOnChangeGear()`): source `user_setting`.
2. **What was learned** about this car and stored under its key (periodic or on-change): source `learned`. It changes only on
   strong contrary evidence (below), and every change is kept with its reason.
3. **The built-in table** (`BuiltInCars.STANDARD`): `on_change`, source `built_in`. It lists only cars whose gear behaviour is
   in the project's notes. Today that's the **2023 Honda Accord** (`honda/accord/2023`), from our note that it
   "sends its gear only when it changes, never when it connects" (first drive 2026-12-05). **No log of it is in this
   repository.** The 2016 Ford Expedition is **not** listed: the notes have no gear behaviour and no log for it. The table is
   a _prior_, and the learner overrides it on the same strong contrary evidence as any other verdict.
4. Otherwise **undetermined**, source `assumed_undetermined`: treated like on-change until the car is seen repeating.

### The car key (`CarKeys`)

Use one key per car everywhere: the table, the settings, what's learned and the app's per-car preferences.

```kotlin
val key = CarKeys.of(identity.make, identity.model, identity.year, identity.headUnitMake, identity.headUnitModel)
```

Each part is cleaned: control characters and `/ ; =` become spaces, white space collapses, and the result is trimmed,
lower-cased and cut to 64 characters. An empty part counts as missing. The key is then:

- **`make/model/year`** (`honda/accord/2023`) when make and model are both present; a missing year is `unknown`.
- Otherwise **`partial:make=..;model=..;year=..;hu-make=..;hu-model=..`**, with only the parts that exist, in that order.
- Otherwise **null**: the car isn't identified and nothing is remembered.

The software build, version and display name aren't part of the key, so an update doesn't make the car look new. If the head
unit's identity arrives after the link is up, `monitor.identifyCar(key)` sets it, and anything learned in the meantime is
filed under that key.

### The learning rule (`GearLearner`, pure)

The verdict has to depend on what the car does, not on scheduling. So inputs are made duplicate- and order-insensitive first,
and every threshold has a margin. Only trusted gear reports with a real value are gear events. Trusted real readings of other
signals show both that the car was talking **and** that the link was alive; liveness ticks show only that the link was alive.
All times are the arrival times the app stamps.

| Quantity | Value | Why |
| --- | --- | --- |
| Same-value reports closer than | **200 ms** count once | Two samples in one batch, duplicate delivery, a burst. |
| Settling time after a run's first report | **4 s**: further reports of that value count for nothing | The burst of initial values when the sensor channel starts, or a re-ask a few seconds later, isn't a cadence. |
| Periodic: counted repeats | **at least 4** after settling, mean interval **at most 15 s**, every interval between **0.4x and 2.6x** the mean | Several repeats at a regular cadence, tolerating jitter, one lost sample (2x) and two landing together. A 1 Hz car is called periodic after about 7 s. |
| Periodic: second confirmation | **10** regular repeats | A long run counts as a second, independent confirmation (see below). |
| On change: silence about the gear | **at least 30 s** (twice the slowest cadence called periodic) | A periodic car with one report lost still has gaps below this, so only a truly silent car passes. |
| On change: evidence throughout the silence | link alive **and** other trusted readings arriving, no gap over **3 s** (2 s window + 1 s) | Silence only means something if the car was talking and the link was up. Evidence is merged into spans, so late or reordered ticks don't matter. |
| On change: then | a trusted report of a **different** value | The car speaks up when the gear changes. A run that looked periodic never qualifies. |

Anything else is no finding: the car stays undetermined and is held like an on-change car (see below). For example, the
simulated head unit's short drive (Park, Drive after 1 s, Park after 5 s) is never classified, however it's delivered. A real
drive that sits in Drive for over 30 s with other readings flowing, then reaches Park, classifies an on-change car.

**A verdict is sticky.** The first finding about a car sets its verdict. A finding that **disagrees** with the current verdict
(learned or built in) only counts towards a change. The verdict changes after **two confirmations**: a periodic run is one at
4 repeats and a second at 10, and an on-change pattern is one each time. A supporting finding clears the count. For a car with
**no verdict yet**, one periodic finding stops the hold at once.

Each change is recorded with its evidence. Read it with `resolver.history(key)`, `resolver.learnedBecause(key)` or
`GearExplanation.learnedSentence`. That sentence gives only the evidence: "It sent no gear for 35 s while other data kept
coming, then a new gear." Connection details in the app shows it after `deliverySentence`, which already says the mode was
learned. `forgetLearned(key)` starts over.

Verdicts are written to the `GearDeliveryStore` under the car key: `InMemoryGearDeliveryStore`, or
`FileGearDeliveryStore.open(path)` for one JSON file (`{"schema":1,"cars":{...}}`). The file goes through the same `StoreFiles`
`replace()` as the automation files, with an fsync before the rename (see
[Storage](#storage-rule-changes-the-run-ledger-and-their-files)).

An unreadable or newer file is kept aside as `.unreadable` (then `-2`, `-3`; an earlier copy is never replaced), and the store
starts empty (see `loadProblem`). If the file can't be moved aside, every write is refused so nothing overwrites it. The
evidence and history fields are optional, so older files still load. **Simulated**: JVM tests with injected write, fsync and
rename failures.

### What is held, and what is not

A **trusted Park** that is still the newest gear report counts beyond 2 s (as `VerifiedPark(TRUSTED_GEAR_PARK)`, row 7) only
while **all** of these hold, and only for a car whose mode is `on_change` or `undetermined`. `DrivingPolicy.holdStatus` checks
them, and the first one that fails gives the `GearHoldCode`:

1. it is still the newest gear report from any source (`no_park_report` otherwise);
2. the car link has been **continuously up since that report** (a drop, even one that returns with the same session id, or
   a new session, ends it: the car must report its gear again; a new session also clears the store)
   (`not_held_link_interrupted`);
3. **nothing showed movement since it was received** (`not_held_moved_since_park`): no speed above zero, restriction flag
   or other gear, from any source, received at or after it, however stale that evidence is by now. While such evidence
   is fresh the decision is `Driving` and the code is `not_held_contrary_evidence`;
4. the link's own **liveness is fresh**: the caller reported it with `monitor.onLinkAlive(receivedAtMs)` within the last 2 s,
   and not from before this connection came up (`not_held_no_liveness_reports`, `not_held_link_silent`). Necessary, never
   sufficient: trusted sensor readings do **not** count as liveness for _holding_ (they do for _learning_);
5. **movement is observable**: speed or driving status is declared or delivered on a sensor channel that is not lost, and
   not every movement sensor has failed since (`not_held_no_movement_signal`, `not_held_movement_lost`,
   `not_held_gear_not_reestablished`; row 12 and [below](#movement-must-stay-observable));
6. **the car stayed observable, by its readings**: from the report until now, trusted speed or driving-status readings
   (any value) never left a gap longer than the car's **movement-data limit**, 10 s by default ([below](#the-movement-data-limit-always-on)).
   The report itself counts as the first reading. While the gap is open: `not_held_movement_data_stale`; once readings
   resume after a gap: `not_held_gear_not_reestablished`, and only a new Park report holds again.

Conditions 2 and 4 only show that the link is up. Conditions 3, 5 and 6 show that we'd still see the car start moving, which a
held Park depends on.

- Zero speed, a missing gear or stale data never establish Park on their own.
- An untrusted Park is never held.
- When a car classified as periodic stops sending its gear, the report goes stale and the decision is `Unknown`.
- **Connecting to an already parked car isn't a parking event.** A "whenever I park" rule still needs `Driving` first in the
  session.
- A held Park isn't a new one, so it never fires a rule twice.

### Inputs the app feeds, and when each must be stamped

Every input takes the time it was **received**, on the monitor's clock. That's the `VehicleClock` it was built with; the default
is `MonotonicClock`, based on `nanoTime`. The app gives the monitor, its store and the automation engine one
`SystemClock.elapsedRealtime()` clock, the same one `:car` stamps receipts on.

**Stamp on the receiving thread, at receipt**, and pass that time along. If you stamp when you get round to processing, a hold
lasts as long as your backlog (measured: a worker busy for S ms stretched a hold from 2 s to S + 2 s). The defaults (`now`)
are for callers that really are the receiver.

For every input:

- A time in the **future** is refused and changes nothing. It's never clamped, so a bug can't lengthen a hold. Link and loss
  events always apply, with their time clamped.
- A time older than one already seen changes nothing. **The latest receipt wins**, so arrival order doesn't matter (tested
  with shuffled orders).
- A sample older than one the store already has from that provider isn't stored. Its receipt still counts for the movement
  latch and as a movement reading, so processing order can't change a decision.
- A trusted reading dated before the current connection is never Park evidence, even while fresh. It never shows that movement
  can be seen, and never counts as car data or as a movement reading. A batch from an earlier connection that's handled late
  therefore can't prove or extend anything in the next one. Movement evidence it carries still counts.

| Input | Feed it from | Effect |
| --- | --- | --- |
| `onLink(event, atMs)` | session lifecycle | New connection: hold, learner span, sensor loss, declarations and movement readings reset (the movement latch is not: it only ever blocks older Park reports). |
| `onLinkAlive(receivedAtMs)` | **every** message received from the head unit (pings, video acks, sensors) | Condition 4 only. Never counts as a movement reading. |
| `onSample(sample)` with `observedAtMs = receivedAtMs` | the sensor channel's values | The evidence; the movement latch (any source); movement readings (trusted speed and status); car data, learning, "movement delivered". |
| `onCarDataAlive(receivedAtMs)` | **sensor-channel traffic only**: any batch, even one with nothing we map | Car-data age for display ("No data from your car for N"). Never keeps Park. Never from pings or acks. |
| `onSensorChannelOpened(provided: Set<VehicleSensor>, atMs)` | the head unit opened the sensor channel; what it offered and accepted | Declares availability; ends a lost state. Call after `LinkUp`. |
| `onSensorAvailability(sensor, provided, atMs)` | a single sensor's start request accepted, rejected, or the head unit reporting an error for it | Declares one sensor. A **movement** sensor (speed, driving status) reported unavailable stops counting as delivered; when none is left, a hold ends at once (below). |
| `onSensorChannelLost(reason, detail, atMs, detailCode)` | the head unit closed or refused the channel; a required sensor's start was rejected or unanswered | Ends any hold **at once**, see row 12. |
| `onSensorChannelLost(detailCode: SensorLossDetail, atMs)` | the head unit reported an error; a channel open was never answered | The same, with the detail's nearest reason and its own code and sentence. |

`SensorLossReason`: `channel_closed`, `channel_refused`, `start_rejected`, `start_unanswered`. `VehicleSensor`: `gear`,
`speed`, `parking_brake`, `driving_status`. The monitor doesn't know any `:link` or `:car` types; the app
maps its events onto these.

**Finer loss causes (`SensorLossDetail`).** `:link` can report two causes that the four reasons don't name:

- The head unit reported an error for a sensor: `head_unit_error_reported`, nearest reason `start_rejected`, "Your car reported
  a sensor error."
- A channel open was never answered: `channel_open_unanswered`, nearest `channel_refused`, "Your car never started sending
  sensor data."

They're **not** `SensorLossReason` values, so code that switches exhaustively over that enum keeps compiling. Pass them as
`detailCode`, as the app does. Read them back with `monitor.sensorLossDetail` and `GearExplanation.sensorsLostDetail`.
`GearExplanation.lossSentence` gives the finer sentence if there is one, and the reason's otherwise. You can ignore the detail
without changing anything else.

### Movement must stay observable

A hold needs a movement signal to be **positively available** in this connection. Either the car **declared** speed or the
driving-restricted status (`onSensorChannelOpened` / `onSensorAvailability`), or it **delivered** a trusted real reading of one
of them. An untrusted source, "not reported", or a reading from an earlier connection or from before a sensor-channel loss
doesn't count.

Without that signal nothing is held: a car that sends gear Park once and never sends speed or status is `Unknown` 2 s later
(`not_held_no_movement_signal`). The readings must also keep arriving
([the movement-data limit](#the-movement-data-limit-always-on)). A declared sensor that never sends keeps a Park report for at
most the limit after the report.

**Which cars don't keep a hold:**

- Cars that neither deliver nor declare speed or the driving-restricted status in a connection are never held.
- Cars whose speed and status stop arriving while parked are held for the limit, then not.

The monitor can't tell either from a car whose speed channel is dead. If the app doesn't call the declaration inputs, a car is
judged on delivered readings only. Our notes don't say whether the 2023 Accord sends speed, or how often while
parked; [a first real-car observation](#what-a-first-real-car-observation-of-the-accord-should-record) has to record it.

**A movement sensor that fails stops counting.** Availability is judged per sensor. `onSensorAvailability(SPEED, false)` (or
`DRIVING_STATUS`) forgets that the sensor ever delivered. Then:

| Situation | Decision for a held Park | `GearHoldCode` |
| --- | --- | --- |
| One movement sensor failed, the other declared available or delivering | still held; the sentence says which one is gone | `held` (`movementUnavailable` set) |
| Every movement sensor that was providing has failed | **ends at once**: `Unknown` | `not_held_movement_lost` |
| One of them returns (a reading received after the failure, or declared again), gear not reported since | still `Unknown` | `not_held_gear_not_reestablished` |
| ... and then a Park report received at or after that moment | `VerifiedPark`, held again from then on | `fresh`, then `held` |

The held sentence gets "Speed data stopped. Driving status still works." appended, or the mirror image for driving status. The
other two are "Speed and driving status stopped." and "Movement data is back. Gear not reported since." The decision is the
ordinary `Unknown` the table gives for the readings left, with no new `UnknownCause`; the hold code says why.

- Failures and readings are judged by the time they were **received** (`atMs`). A reading received at or before the failure
  doesn't bring the sensor back. A failure received before a reading that was delivered later doesn't remove it.
- A Park report that's still fresh (under 2 s) when the last movement sensor fails counts until it ages out, like any fresh
  report. Only the hold ends at once.
- The first time movement can be seen in a connection puts no restriction on the gear report, so gear then speed, the usual
  order, is held.
- Whether a sensor declared available is still sending is up to the movement-data limit, below.

### The movement-data limit (always on)

A held Park needs the car's own **trusted speed or driving-status readings** to keep arriving, with no gap longer than the car's
limit from the Park report until now. Any value counts (speed above zero ends the hold anyway), and so does a new Park report,
which starts a new hold. Link liveness, sensor-channel traffic, night mode, the parking brake, untrusted readings and "not
reported" values don't count.

Readings are kept per connection as receipt-time spans (`MovementCoverage`), so processing order doesn't change the answer. If
readings were received in time but processed late, the hold stands.

| Situation | Decision | `GearHoldCode` |
| --- | --- | --- |
| speed or status received within the limit, all along | held `VerifiedPark` | `held` |
| nothing received for longer than the limit, now | `Unknown` (whatever the table gives) | `not_held_movement_data_stale` |
| readings resumed after such a gap, no gear report since | `Unknown` | `not_held_gear_not_reestablished` |
| ... then a trusted Park report (received after the last movement) | `VerifiedPark`, held again from then on | `fresh`, then `held` |

After a lapse only a **new Park report** restores Park, as after a movement-sensor failure: the car could have shifted and moved
during the gap without being seen. The sentence is "No speed or driving status for 12 s. This car's limit is 10 s."

**The limit.** Read it with `resolver.movementRequirement(carKey)`, which always returns a value. Set it with
`setMovementRequirement(carKey, withinMs)`: **3 s to 10 min**, or `null` for the default of **10 s**. You can't turn it off.
The app's Car display page offers 5, 10, 30 and 60 s.

10 s tolerates a 1 Hz speed with several readings lost in a row, and stops a stalled channel from holding Park for longer. A
strict 2 s window would end the hold for a car with a slow speed cadence. A Park report keeps the smallest limit in force since
it was first evaluated: narrowing the setting applies at once, and widening it never revives a report that lapsed.

The limit is stored in the car's record as `carDataWithinMs`, the field name of the rule it replaced, so older files load
unchanged. Their values (1 s to 1 h before) are clamped into the range, and `null` or absent means the default.
`GearExplanation.movementRequiredWithinMs` and `movementDataAgeMs` give the limit and the age of the newest reading.

**The tradeoff.** A car that sends **neither speed nor driving status while parked** loses its held Park after the limit. It gets
it back only when it reports Park again, which for an on-change car means after a shift. We don't know yet whether the Accord
sends speed while parked.

**Car data, for display only.** `onCarDataAlive` and trusted readings give `carDataAgeMs` and `noCarDataYet`, which the app shows
("Last data from your car 3 s ago."). With a limit above 30 s, `carDataQuiet` is true once the car has sent nothing for over
30 s while Park is held, and the sentence says so ("No data from your car for 31 s. Park is kept for up to 1 min.").
`not_held_car_data_quiet` is no longer produced; the name stays reserved.

### Why Park is (or is not) held: `VehicleView.gear`

`monitor.recheck().gear` (or `monitor.view().gear`) is a `GearExplanation` built with every evaluation:

| Field | Stable code (`wire`) | Sentence |
| --- | --- | --- |
| `mode`: `DeliveryMode` | `periodic`, `on_change`, `undetermined` | `deliverySentence`: "This car sends its gear only when it changes. Learned from this car." |
| `source`: `DeliverySource` | `user_setting`, `built_in`, `learned`, `assumed_undetermined` | (in `deliverySentence`) |
| `learnedBecause`: `LearnEvidence?` | set only when `source` is `learned` | `learnedSentence`, the evidence only: "It repeated the same gear 4 times, about every 1 s." |
| `hold`: `GearHoldCode` | `fresh`, `held`, `no_park_report`, `not_held_periodic`, `not_held_link_interrupted`, `not_held_link_silent`, `not_held_no_liveness_reports`, `not_held_contrary_evidence`, `not_held_sensors_lost`, `not_held_no_movement_signal`, `not_held_car_data_quiet` (no longer produced), `not_held_movement_lost`, `not_held_gear_not_reestablished`, `not_held_moved_since_park`, `not_held_movement_data_stale` | `sentence`: "Park reported 4 min ago, no movement since. This car sends its gear only when it changes." |
| `movementRequiredWithinMs`, `movementDataAgeMs`, `carDataAgeMs`, `carDataQuiet`, `noCarDataYet`, `sensorsLost`, `movementObservable` | the car's movement-data limit, the age of the newest speed or status reading, how long the sensor channel has been quiet, whether the quiet sentence applies, why the channel is lost, whether movement can be seen | |
| `lastReport`, `lastReportAgeMs` | the newest gear position any source reported and its age | |

As above, branch on the codes: they're part of the public contract, and the sentences may be reworded.

### Residual risks

These measurements feed the open questions on the [movement timeout](../DECISIONS.md#1-movement-timeout),
[Accord gear delivery](../DECISIONS.md#2-accord-gear-delivery) and [slow receivers](../DECISIONS.md#12-slow-receivers).

W is the car's movement-data limit: **10 s by default**, 3 s to 10 min per car, never off. Durations are for a **wrong**
`VerifiedPark`, measured from the moment the car starts moving. Every action rechecks at once.

The published decision flow can lag by up to 0.5 s more while a car link is up, because `CarCoordinator` refreshes the monitor
every 0.5 s for as long as a link exists. The automation engine's 0.25 s step runs only in a car session with an active rule,
and the vehicle tile's 1 s frame only while a tile is drawn in a session, so neither sets this bound. `TickerGatingTest` in
`:app` shows a time-only lapse published within 0.5 s with both of them off.

The tests named in the table are all JVM tests (**simulated**).

| # | Risk | Concrete sample sequence | Wrong `VerifiedPark` lasts | Bounded by |
| --- | --- | --- | --- | --- |
| 1 | **Sensor channel stalls silently**, projection alive, nobody calls `onSensorChannelLost` | gear Park, speed 0 every second until t=60 s; then only ping answers and video acks; the car drives from t=60 s | **at most W after the last speed or status reading** (t=70 s here); keepalives never extend it | W (`ParkInvalidationTest.residualRisk1_...`); earlier if the link dies or the app reports the loss |
| 2 | **Sensor channel closed or refused**, and the app reports it | as 1, plus `onSensorChannelLost(channel_closed)` at t=20 s | **0 ms** (`Unknown(SENSORS_LOST)` at once) | the app wires it (`CarVehicleLink`; on the emulator bench 51 to 56 ms from the simulated head unit closing the channel to a restricted screen). A channel that stalls without closing is row 1 |
| 3 | **Channel alive, speed and status stalled**, other data keeps arriving | gear Park, speed 0 and status off at t=0; then night-mode batches every second; the car drives; speed never changes | **at most W after the last speed or status reading** (other traffic never counts) | W (`residualRisk3_...`) |
| 4 | **No movement signal at all** | gear Park once; speed and status never delivered or declared | **at most 2 s**: the Park report's own freshness; never held | by construction |
| 5 | **Periodic car not yet classified** | connect; Park at 1 Hz from t=0.1 s; Drive at t=3 s, that one report lost | until the next Drive repeat: **at most one cadence (1 s here)**, or a speed > 0 reading | the cadence; the car is called periodic (hold off) at t=7.1 s |
| 6 | **Slow or irregular periodic car** (a report slower than every 15 s is never called periodic) | 30 s cadence; Park at 0; Drive at 5 s waits for the 30 s repeat | until a speed > 0 reading, the next Drive report, or W after the last speed or status reading, whichever is first: **at most W** when speed stalls, moments when it reports the motion | speed; W |
| 7 | **Gear change never delivered, car stationary** | on-change car in Park; Drive selected at standstill; that report lost; the car pulls away | until a **speed > 0 or restriction reading arrives**: moments if the car reports speed while moving; if those stall too, at most W | speed delivery; W (row 1 or 3) |
| 8 | **A busy consumer** (M2) | last real message at t; the app's worker is busy S ms, then handles the buffered liveness and batch | **2 s** after t, whatever S is: `:car` stamps every message at receipt and the app passes those times (`SensorChannelWiringTest.aSlowWorkerDoesNotExtendAHold`) | the 2 s liveness window, and W on the readings' receipt times. Not covered: time a message waits before `:link`'s reader reads and stamps it; an inference from the code, not measured |
| 9 | **Stale batch across a reconnect** | connection N's last Park batch handled after N+1's `LinkUp` | **0 ms**: Park evidence received before the current connection never counts, fresh or held | receipt-time stamps (`SensorSafetyTest.aStaleBatchFromAnEarlierConnection...`, `ParkInvalidationTest.invariant7_...`) |
| 10 | **Learner wrong** | a car called periodic that is not, or on-change that is not | periodic wrongly: hold off, Park lapses after 2 s (the safe direction). On-change wrongly: held exactly as an undetermined car is, so rows 1, 3, 6 and 7 apply | W |
| 11 | **Movement seen, then aged out** (the defect fixed on 2026-12-19) | gear Park at 0; speed 8 at t=4 s; the reading expires at 6 s; keepalives continue | **0 ms**: the Park report never counts again (`not_held_moved_since_park`) until a new one is received after the movement | the movement latch, from any source (`ParkInvalidationTest.reproduction_...`, `invariant1_`..`invariant3_`) |
| 12 | **Every movement sensor reported unavailable**, and the app reports it | held Park; `onSensorAvailability(SPEED, false)` and `(DRIVING_STATUS, false)` at t=20 s; the car drives | **0 ms** for the hold (`not_held_movement_lost`); a Park report still fresh (under 2 s) lapses within 2 s. Does not resume on an old gear report | the app passes each sensor's failure with its receipt time (`SensorChannelWiringTest`). A sensor that stops without being reported is row 1 or 3 |
| 13 | **One movement sensor reported unavailable; the other is only declared** | opened with gear, speed and driving status; speed fails at t=10 s; driving status never sends; the car drives at 60 s | **at most W after the last speed reading** (t=19 s here) | W (`residualRisk13_...`) |
| 14 | **Untrusted contrary data** | trusted Park, then a phone-sourced Drive, speed > 0 or restriction | none: the hold ends, and the Park report never counts again | contrary evidence is taken from any source |

Within W of its last reading, a channel that has silently stalled looks the same as a parked car that's simply quiet. If the
car starts moving in that window, Park is wrong for the rest of it (rows 1, 3, 13). W can't be 0 for an on-change car: it
doesn't repeat its gear, so it needs the hold. A shorter W narrows the window but makes a quiet parked car lose its Park
sooner. The bounds were last derived on 2026-12-19.

The other side of that tradeoff affects availability, not safety: **a car that sends neither speed nor driving status while
parked** loses its held Park W after its last reading and regains it only on a new Park report. Whether 10 s is the right
default is [still open](../DECISIONS.md#1-movement-timeout).

Other, smaller points:

- **A car that never reports its gear at connect** (the Accord, per the notes) has no Park to hold until the first shift;
  connecting parked is `Unknown` until then. The brake path (row 8) does not help: the Accord never sends the brake.
- **The built-in Accord entry comes from our notes, not a log.** If that car does repeat its gear, the learner
  overrides the table, but only after two confirmations (a regular run of 4 repeats, then of 10).
- **A real drive may be too short to learn from.** On change needs 30 s of silence about the gear with other readings
  flowing; a shorter drive teaches nothing (the car stays undetermined, which is held).
- **Learning needs traffic.** A car that sends nothing but its gear is never learned on-change; it stays undetermined.
- **Timestamps are whatever the caller passes.** Receipt times give exact behaviour. Late stamps give a late hold: S + 2 s for a
  stall of S, measured at 4.4 s before the app passed receipt times (row 8). A stalled transport that delivers everything at
  once looks like a burst, which is counted once and falls in the settling time. It also looks like a silent stretch with no
  other evidence, which proves nothing.
- **Speed below zero is not movement here.** `:car`'s mapping gives the policy the absolute speed, so a reversing car reads
  above zero; a source that passes a negative number is not treated as moving (neither by the policy table nor the latch).

### What a first real-car observation of the Accord should record

Park the car, connect, and log with timestamps taken at receipt. Replace the values with synthetic data in anything you commit.
Record:

1. Which sensors the head unit offers and accepts, especially **speed** and **driving status**. The movement rule needs one.
2. Every gear message, including **none at connect**.
3. Every other sensor message (speed, restriction flag, anything else) and its interval, plus the interval of the link's own
   traffic.
4. A shift to Drive and back to Park: exactly when each gear message arrives, whether it **repeats**, and for how long.
5. What arrives while parked for ten minutes, in particular whether **speed or driving status keeps arriving, and at what
   interval**. That decides whether the 10 s movement-data limit keeps its Park.
6. What `monitor.recheck().gear` says at each step.

This confirms or refutes `on_change` and gives us a fixture to replay. It also shows whether the Accord's other traffic is
frequent enough for the learner, the 2 s liveness window and the movement-data limit.

## Triggers and arming

`BecameParked` ("whenever I park") fires when the decision becomes `VerifiedPark` **after driving was positively observed
(`Driving`) earlier in the same car session and since the rule last fired**. Park must also persist for the dwell, by default
1 s of consecutive evaluations.

- A stop at a light is `Driving` or `Unknown`, never Park.
- A sensor gap (`Unknown`) neither fires nor disarms the rule, but it restarts the dwell.
- Repeated Park samples don't fire again; only driving re-arms.
- A new session starts disarmed. Only approved, unpaused rules are tracked, so approving, resuming or editing a rule also
  starts it disarmed.

`SignalCrossed` follows the same edge discipline.

`StartedDriving` fires when the car first moves in a session (speed above zero or its restriction flag,
`VehicleView.movedSinceMs`). It doesn't need Park to have been confirmed first, because some cars never confirm it. To fire
again it needs a verified Park of 1 s and then any `Driving` decision, so a stop at a light doesn't count as a new start. A gear
other than Park isn't a first start on its own, since a manual car stands in neutral. A rule approved, resumed or edited while
the car is moving waits for the next Park.

The other triggers:

| Trigger | Fires | Needs a car |
| --- | --- | --- |
| `SignalSwitched(signal, on)` | when an on/off reading changes to `on`; armed by the opposite in this session | yes |
| `CarConnected` | once at the start of a session; a dropped link that comes back is the same session | yes |
| `CarDisconnected` | when a session ends for good; its conditions ask about the car as it was last seen | no |
| `TimeOfDay(minuteOfDay, days)` | at that local time, up to 10 min late, once a day; later than that is recorded as `MISSED` and not made up | no |
| `LightChanged(dark)` | when it gets dark or light: by the car's night setting while it sends one, else by the phone | no |

The time and the phone's light are injected (`Surroundings`). Without a car, a rule runs under a key of its own (`away-…` in
place of a car session, new for every stretch without a car). Once per trip then means once per stretch, and an "only in Park"
action never runs. The host has to step the engine for these: `:app` does so every 15 s while such a rule is on, and only while
its process runs.

`AutomationEngine.history(id)` gives a rule's last firings, newest first, each with its wall clock and `sentence`. The ledger
keeps at least five per rule, however busy the others are.

A rule approved with `Allowance.VERIFIED_PARK_ONLY` keeps that condition until someone removes it in the editor. Removing it
un-approves the rule and shows the new preview for approval.

### Writing a rule (`RuleDraft`) and reading one (`RuleWords`)

`RuleDraft` is a rule with parts still missing. `rule(id)` gives the `AutomationRule`, or null, and `missing` says which part to
fill in. If you open a rule as a draft and save it unchanged, it keeps its fingerprint and so its approval, because a condition
keeps the text it was read from until it's changed. `RuleWords` puts signals and conditions into words ("the fuel level is
below 20 %") for previews, explanations and run records. A condition that no sentence covers stays a formula, with the readings
by name.

`ActionExecutor.check(action)` says before approval whether an action can run here: `Fine`, `Note` (shown with the preview) or
`Refused` (the preview's `problems`; `approve` returns `RuleChange.Invalid`). You can still store a refused rule.

Approval is bound to the definition (trigger, conditions, actions, limits), so any edit un-approves. `approve(id, fingerprint)`
takes the fingerprint from the preview that was shown. Each firing claims `ruleId/sessionId#edge` in the ledger before anything
runs, and the engine rechecks the driving policy right before each Park-only action.

## Fixture format (`src/test/resources/timelines/*.timeline`)

One event per line, synthetic data only. `#` starts a comment. Offsets are milliseconds from the start.

```text
@format autobahn-timeline 1
@name drive then park
@source obd untrusted                  # car (trusted head unit), phone (untrusted), synthetic exist already
0 link up s1                           # up | down | released <session>
0-9000/1000 gear drive car             # <ms> or <from>-<to>/<every>, then signal id, value, source
9000 speed 0 car                       # values: number (signal's unit), on/off, park|reverse|neutral|drive,
10000 gear unknown:not_reported car    #         unknown:<not_reported|no_value|invalid|disconnected>
12000 mark parked                      # ReplaySession.runTo("parked") stops here
13000 restart                          # drop in-memory state, keep ledger and rules; re-announce with link up
```

## Replaying into live objects (`TimelinePlayer`)

`ReplaySession` builds everything fresh. To replay into a store, monitor and (optionally) engine you already have, as the app's
simulated drive and the assistant's dry run do, use `TimelinePlayer(timeline, clock, monitor, engine?)`. The store is
`monitor.store`. You control time in one of two ways:

- A clock you own (`ManualClock`): `advanceTo`, `advanceBy`, `runTo(mark)`, `runToEnd`. The player moves the clock,
  applies each event at its exact time and steps the engine after each event and every `tickMs`.
- A clock that runs by itself (the app's `MonotonicClock`): call `pump()` from your own ticker. It applies every event now
  due, stamped with the clock's time, and steps once; it never moves time. `advanceTo` and friends throw on such a clock.

Offsets are relative to the clock's reading when the player was made (`originMs`). `restart` lines call your `onRestart`
for a fresh `PlayerRuntime`, or are skipped and counted. With `autoExecute = false` firings wait in `pending` for
`executePending()`. Replaying changes the objects you pass in: `link`
lines move the monitor's link state, and samples enter the store.

## Action position

The engine calls `ActionExecutor.execute(action, context, position)` with an `ActionPosition(runKey, index, count)`. Use
`position.requestId` as your idempotent request id. It's `ruleId/sessionId#edge/index` (for example `on-park/s1#1/0`), unique per
action per firing and the same on a replay or retry, even when a rule uses the same command twice.

The three-argument overload defaults to the two-argument `execute`, so older executors keep working. Extend
`PositionedActionExecutor` to implement only the new one.

## Action results: done, reduced, failed

An executor answers each action with one of three `ActionResult`s:

| Result | Meaning | Rest of the run |
| --- | --- | --- |
| `Done(detail = "")` | The action did what the rule asked. | continues |
| `Partial(detail)` | It was carried out in a reduced form, or its effect is not confirmed yet (a pane requested but not yet observed). `detail` says in plain words what was and was not done. | continues |
| `Failed(reason)` | It did not happen (`open_app` while App windows is unavailable: no shortcut is placed instead). | stops |

How the engine records a run:

| Actions | `RunStatus` | `Outcome` (explanation) |
| --- | --- | --- |
| all `Done` | `EXECUTED` | `RAN` (`ran`) |
| all carried out, at least one `Partial` | `EXECUTED_REDUCED` | `RAN_REDUCED` (`ran_reduced`) |
| some ran, then a `Failed` or a policy stop | `PARTIAL` | `FAILED` |
| the first action failed | `FAILED` | `FAILED` |

`RunStatus.PARTIAL` means the run stopped part way. A reduced action is `EXECUTED_REDUCED`. A `Partial` action followed by a
failure is a `PARTIAL` run, with the reduced action's words in `actionResults`.

**A reduced run counts as having run.** `RunStatus.counts` is true for it, so cooldown and once-per-trip treat it exactly like
`EXECUTED`: the rule doesn't fire again inside its cooldown or in the same car session, and the ledger refuses a second
execution of the same firing. The engine never repeats a reduced action to finish the job; to get the full effect, ask for it
again. The record's `detail` joins the executor's own words for each reduced action, and `actionResults` has one line per action
(`open_app: done in a reduced form (<detail>)`).

The explanation gives the outcome a stable code (`Outcome.wire`: `never_fired`, `in_progress`, `ran`, `ran_reduced`, `failed`,
`held_back`; never renamed or reused) and a sentence (`Outcome.sentence`: "Ran, but not completely."). `RuleExplanation.lines()`
adds the last run as a sentence ("Ran when you parked, but not completely." and the detail).

A dry run executes nothing, so it can't know that a real executor would reduce an action. It reports every action as would-run
in full, and counts an `EXECUTED_REDUCED` record as would-run if one is present.

**Ledger compatibility.** The file schema is still `schemaVersion` 1. Ledgers from before `EXECUTED_REDUCED`, or before the
optional `bootId` and `wallMs` (per record) and `historyLost` (per file) fields, load as they were if they're valid and within
the size limit. It doesn't work the other way: a build older than these additions can't read a ledger this build wrote. It
reports the file unreadable and leaves it alone. The rules file is unchanged. For what this build does with a file it can't
read, see Storage below.

## Storage: rule changes, the run ledger and their files

Both automation files and the per-car gear file go through `StoreFiles` (`automation/StoreFiles.kt`). `:app` (places,
wallpapers, the profile backup) and `:assistant-android` (long-term memory) use it too. Its system implementation uses only
calls Android 10 (API 29) has: `java.io` streams and the `java.nio.file` calls of API 26.

Every write is `replace()`: write `<name>.tmp`, force it to storage (fsync), rename it over the file. A crash at any step leaves
the old file or the new one. A leftover `.tmp` is never read, and the next write replaces it. The directory entry isn't fsynced,
because Java has no portable call for that. Tests pass a `StoreFiles` that fails a chosen step.

**Rule changes are written before they take effect.** `AutomationEngine` hands the whole new rule set to `onRulesChanged`, which
throws `IOException` if it can't store it, and commits the change only then. If the write fails, the engine returns
`RuleChange.NotSaved(rule, inEffect, failure)` and nothing reports success:

| Change | When the write fails |
| --- | --- |
| propose, approve, resume, an edit that keeps its approval | not made (`inEffect = false`): memory stays as the file; the page offers Retry, which asks again |
| pause, delete, an edit that takes an approval away | made in memory anyway (`inEffect = true`, fail closed): the rule stops now; `hasUnsavedRules` is true until a write works |

A stricter change that's in effect but not saved is undone at the next start, because the file still has the old rules. The app's
Automations page says so and offers Retry (`saveRules()`). Any later successful write stores the whole set, including that
change. We apply a failed pause or delete anyway because dropping it would leave a rule running that you just stopped.

`StoreFailure.kind` gives the reason (`NO_SPACE`, `NOT_PERMITTED`, `UNREADABLE`, `IO`). If the app's rule file can't be read or
decoded, it's moved aside to `rules.json.unreadable` (then `-2`, `-3`; an earlier copy is never replaced) and the app starts with
no rules. If it can't be moved, every save is refused (`UnreadableStoreException`) so nothing overwrites it.

All of this is **simulated**: JVM tests with injected write, fsync, rename and read failures, and a rebuild from disk after each.
None of it is verified on hardware.

**An unreadable run ledger** is never deleted or guessed at. `FileRunLedger.open` keeps its bytes as
`ledger.json.unreadable` (then `-2`, ...) and replaces the file with an empty ledger that records a `HistoryLoss`: when, why and
where the copy is. It returns `LedgerOpen.Recovered`, and the app's Automations page says so. Invalid UTF-8, duplicate keys and
nonpositive edges count as unreadable too.

If the file can't be read, exceeds 8 MiB, or either recovery write fails, the original stays in place. The fallback ledger then
carries `HistoryLoss` in memory and refuses all claims, even at zero cooldown. Restore storage and reopen.

After **durable** recovery:

- **Cooldown.** The loss counts as a run of every rule at discovery until that rule has a newer counted run.
- **Once per trip and the claim key** (`ruleId/sessionId#edge`) both name the car session, so neither needs holding. Session ids
  are unique per attach and process, and the lost file's sessions ended with the process that wrote it, so nothing in it could
  match a session now.

Interrupted `CLAIMED` becomes `HELD_BACK`; interrupted `EXECUTING` becomes `FAILED` because actions may already
have happened. Both carry `INTERRUPTED` and neither retries. A failed interruption blocks further writes until
`interruptUnfinished` succeeds or a fresh engine recovers the ledger. **Simulated** (`LedgerRecoveryTest`).

**Bounded history** (`RunRetention`). On load and after changes, the ledger keeps the last 50 records and all unfinished ones. Per
rule id it also keeps the latest five plus three witnesses: the latest finished counted run, the first finished counted run this
trip, and this trip's highest edge.

Claims are strictly increasing per rule and session. Even a compacted edge can't be reused, because a higher edge proves it
retired. Sessions must be unique and sequential, so never submit a new claim for a closed session. Deleted ids still protect
recreated rules.

Above 1,024 retained records, default retention refuses new claims so that it never discards required state. The active file is
rewritten whole and capped at 8 MiB; quarantine copies are separate. Dry-run reports come from ordered replay events, not the
retained tail. **Simulated** (`RetentionTest`, `LedgerSizeTest`, `LedgerEnduranceTest`): these count retained records and file
bytes. They don't measure heap, power loss or storage wear.

**Rules for callers.**

- One writer. A session id per attach and process, never reused. `nextEdge` values only go up within a rule and session,
  and a skipped number is retired too. At `Int.MAX_VALUE` every further claim is a duplicate.
- `Duplicate.existing` is the exact record, or for a compacted number a higher edge of the same sequence. `get` may
  return null and `begin` may return `NotFound` for an evicted record. Neither allows the action to run.
- `ClaimResult.Unavailable` and `TransitionResult.Unavailable` mean stop. Never turn a failed or interrupted action into
  a retry. `RunRetention.KEEP_ALL` is for comparison tests only.
- `LedgerOpen.Recovered` and `migrationPending` are different states. The app shows the first on its Automations page;
  nothing in the app reads `migrationPending`.

**When the ledger cannot be used.**

1. Stop the automation and read the reason. Do not clear app data, restore an older ledger, replay a pending action or
   put a `.tmp` in place of the file: only a file that was renamed into place counts.
2. `HELD_BACK` with `INTERRUPTED` never began. `FAILED` with `INTERRUPTED` may have acted, so check what happened.
3. A copy named `ledger.json.unreadable` (or `-2`, ...) is the original. Keep it, and do not salvage single records.
4. If the file stayed where it was (unreadable storage, over 8 MiB, or a failed recovery write), every claim is refused.
   Fix the storage and reopen. If it is over the size or record limit and finishing runs does not shrink it, leave
   automations stopped: that needs a reviewed migration.
5. Retry failed rule saves before a restart. An unsaved pause or delete holds only in memory.

A cooldown counts from the rule's latest counted run in claim order.

**Cooldowns across a reboot** ([question 13](../DECISIONS.md#13-cooldowns-and-retention)). Records are stamped
on the monotonic clock (`elapsedRealtime` in the app), which starts again at every boot. Each claim therefore also gets the boot
(`bootId`) and the wall clock (`wallMs`) from the ledger's injected `BootClock`. The app passes `Settings.Global.BOOT_COUNT` and
`System.currentTimeMillis`, so `:vehicle` sees no Android. `Cooldown.remaining` decides:

| The rule's latest run was | Elapsed time is |
| --- | --- |
| in this boot | the monotonic difference, exactly (the wall clock is ignored) |
| in another boot | max(this boot's uptime, wall now - wall then), clamped to [0, cooldown] |
| of unknown boot, stamp not in the future | the monotonic difference (it may be this boot; the shorter of the two readings) |
| of unknown boot, stamp in the future or `EARLIER_BOOT` | uptime only; without an origin, no credit |

Only distinct known boot ids allow wall-time credit. After a confirmed reboot, moving the clock forward can therefore end a
cooldown early, but moving it back can't take away uptime. Matching ids with a future stamp give no credit.

At file open, a record with no boot id and a stamp that isn't in the future adopts the current id if available. With either id
missing and an uptime origin, a future stamp is marked `EARLIER_BOOT` so it can't restart the cooldown when uptime catches up.
This also covers `HistoryLoss`. Adoption is stored immediately or on the next successful write.

If there's no trustworthy elapsed time, the rule waits. Once per trip still uses the unique session id. See the **simulated** JVM
cases in `CooldownAcrossBootsTest`.

### Automation storage checks

```sh
./gradlew --offline :vehicle:test --tests 'dev.quantumbagel.autobahn.vehicle.automation.*' --tests 'dev.quantumbagel.autobahn.vehicle.replay.*'
```

Unreadable copies are private, like everything under `noBackupFilesDir/automations/`. Keep them out of backups, logs
and shared evidence. See [cooldowns and retention](../DECISIONS.md#13-cooldowns-and-retention) for the open policy questions.

Still to run on a device, with disposable synthetic rules:

- approve a rule, then a stop at a light, a signal gap, verified Park and repeated Park samples: exactly one run;
- end the process before and after `begin`; start a cooldown and reboot; fill the storage; revoke a permission; unplug
  during startup; deliver a late result. No run may repeat or reach the wrong window, and the page must say what happened.

## Adding a signal

Add one descriptor and use that registry. The store, expressions (`ExprNames.of`), triggers and the timeline parser pick it up
with no other change:

```kotlin
val registry = SignalRegistry.standard().with(
    SignalDescriptor(SignalId("coolant_temp"), "Coolant temperature", ValueKind.NUMBER, SignalUnit.CELSIUS, freshnessMs = 30_000),
)
```

Freshness is per signal (`SignalDescriptor.freshnessMs`), and safety-relevant signals can't exceed 5 s.

Set `onChange = true` for a signal that cars send only when it changes: night mode, ignition, fuel, battery, outside
temperature, odometer, trip distance. Silence then means "unchanged", so the store keeps the car's last value for the whole
session while the link is up and the sensor channel isn't lost. The reading still tells its age. The value ends with the session,
with the sensor channel, or when the car says it stopped providing it. While the link is down it ages like any other. Speed,
gear, parking brake and driving status can never be marked this way and always age in 2 s.

To feed a real source, call `DrivingMonitor.onSample`. Whoever wires the provider decides its `trusted` flag.
