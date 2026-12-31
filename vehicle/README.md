<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# :vehicle

Read-only vehicle signals, the driving policy and approved local automations. Pure Kotlin/JVM: no Android, and the only
dependencies are coroutines and kotlinx-serialization-json. Run the tests with
`./gradlew --offline :vehicle:test`. Everything runs on an injected clock; nothing sleeps.

## Where to look

In [the main package](src/main/kotlin/dev/quantumbagel/autobahn/vehicle/), follow a reading from `signals/` through
`policy/` to `automation/`. For a parking trigger, start with [ParkEdgeReplayTest](src/test/kotlin/dev/quantumbagel/autobahn/vehicle/automation/ParkEdgeReplayTest.kt)
and its [synthetic drive timelines](src/test/resources/timelines/).

| Package | What it holds |
| --- | --- |
| `time` | `VehicleClock` (the only "now"), `ManualClock`, `MonotonicClock` |
| `signals` | `SignalRegistry`, `SignalStore` (ages samples on read), `SignalReading`. Unknown is `SignalValue.Unknown(reason)`, never a number. `Units` and `UnitSystem` say and read values in the person's units: signals, rules and stored data keep their own |
| `policy` | `DrivingPolicy.decide` (pure), `DrivingMonitor`, `CapabilityPolicy`, and how a car sends its gear (`GearDeliveryResolver`, `GearLearner`, `MovementCoverage`) |
| `automation` | `AutomationRule`, `Condition`, `AutomationEngine`, `ActionExecutor`, `RunLedger`, explanations, previews |
| `replay`, in `src/testFixtures` | The `Timeline` text format, `ReplaySession` (builds its own store, monitor, engine and clock), `TimelinePlayer` (replays into objects you have). For tests and debug builds: a release never contains it |

## The Park rule

A decision is `VerifiedPark`, `OffTrip`, `Driving` or `Unknown`, and **`Unknown` never counts as Park**. Displays and
automations use the decision; it doesn't restrict anything you ask for ([driving policy](../DECISIONS.md#driving-state)).
`CapabilityPolicy.permits` answers yes in every state, and only automations approved as "only while you're parked" wait for
`VerifiedPark`.

Only fresh readings count: 2 s for speed, gear, parking brake and the head unit's restriction flag. Contrary evidence is
accepted from any source, positive evidence only from a trusted one. The first match wins.

| Link | Fresh evidence | Decision |
| --- | --- | --- |
| no session | (signals ignored) | `OffTrip` |
| dropped | speed > 0, restriction flag on, or gear not Park | `Driving` |
| dropped | anything else | `Unknown(LINK_LOST)` |
| connected | speed > 0 (any source) | `Driving(SPEED_ABOVE_ZERO)` |
| connected | head unit says driving-restricted | `Driving(CAR_RESTRICTS)` |
| connected | any gear other than Park (any source) | `Driving(GEAR_NOT_PARK)` |
| connected | the sensor channel is lost | `Unknown(SENSORS_LOST)` |
| connected | trusted gear = Park, received after any movement, fresh or [held](#what-is-held-and-what-is-not) | `VerifiedPark(TRUSTED_GEAR_PARK)` |
| connected | trusted source says gear **not reported**, trusted brake on and trusted speed = 0, both received after any movement | `VerifiedPark(TRUSTED_BRAKE_AND_ZERO_SPEED)` |
| connected | nothing usable | `Unknown(NO_FRESH_DATA)` |
| connected | speed = 0 without the above (a stop at a light) | `Unknown(ZERO_SPEED_ONLY)` |
| connected | anything else (Park only from an untrusted source) | `Unknown(NO_TRUSTED_PARK_EVIDENCE)` |

**Park evidence must be newer than any movement.** The monitor latches the receipt time of the latest movement evidence from
any source, even if it was processed late. A Park report counts only if it was received strictly after that time and in the
current connection. The latch never goes down: once movement contradicts a Park report, the car must report Park again. Park
and a speed above zero in the same batch aren't Park.

Missing gear, stale data and zero speed never establish Park, alone or together. A link drop leaves `LinkState.Lost`; only an
explicit `SurfaceReleased` reaches `OffTrip`, never silence or a timeout. A new session id clears the store. Call
`monitor.recheck()` right before acting.

## Codes and sentences

Every answer has a **stable code** for logs, tool results and tests, and a **sentence** to show people. Branch on the code and
never parse a sentence. `DecisionCode`, `ReasonCode`, `Outcome`, `GearHoldCode` and `Capability` wire names are never renamed
or reused. Keep enum names out of what people read.

## Asking from another module

`:vehicle` and `:core` don't depend on each other, so a module that sees both needs an adapter, such as `:app`'s
`DrivingGate`. `monitor.capabilityAnswer(cap)` re-evaluates the policy now and returns the decision, whether the capability is
allowed, its code and a sentence. `capabilityGate(cap) { monitor }` looks the monitor up on every call, for a host that swaps
the active one.

## Gear delivery

Some cars send the gear **once, when it changes**, and never at connect. With a 2 s window, verified Park would lapse 2 s
after shifting into Park. Other cars repeat the gear. Autobahn works out which kind a car is and holds a trusted Park report
only for the first kind, and for a car it doesn't know yet, until that car is seen repeating its gear.

`GearDeliveryResolver.resolve(carKey, ...)`, first match wins:

1. **A per-car setting** that isn't automatic (`user_setting`).
2. **What was learned** about this car (`learned`).
3. **The built-in table**, `BuiltInCars.STANDARD` (`built_in`). It has one car, the 2023 Honda Accord, as `on_change`, from our
   notes of its first drive (2026-12-05); there's no log of that drive in this repository. The learner can overrule it.
4. Otherwise **undetermined** (`assumed_undetermined`), held like on-change.

**The car key** (`CarKeys.of`) is the same everywhere: table, settings, what's learned, and the car's own layout in the app. It's
`make/model/year`, cleaned and lower-cased. If make or model is missing it's `partial:` with the parts that exist, and if
nothing is known it's null and nothing is remembered. The software version isn't part of it, so an update doesn't make a car
look new.

### The learning rule (`GearLearner`)

The verdict depends on what the car does, not on scheduling, so inputs are first made insensitive to order and duplicates.
Only trusted gear reports with a real value count, by the time they arrived.

| Quantity | Value | Why |
| --- | --- | --- |
| Same-value reports closer than | 200 ms count once | a batch, a duplicate, a burst |
| Settling after a run's first report | 4 s | initial values, or a second request, aren't a cadence |
| Periodic | at least 4 repeats after settling, mean interval at most 15 s, each 0.4x to 2.6x the mean | tolerates jitter and one lost sample; a 1 Hz car is known after about 7 s |
| Periodic, second confirmation | 10 regular repeats | |
| On change | at least 30 s of silence about the gear while the link was up and other trusted readings came with no gap over 3 s, then a **different** value | a periodic car with one lost report has shorter gaps |

Anything else is no finding. The first finding sets the verdict. After that a finding that disagrees has to come twice, and one
that agrees clears the count. For a car without a verdict, one periodic finding stops the hold at once.

Verdicts and their evidence are in one JSON file (`FileGearDeliveryStore`), written like the [automation
files](#storage-rule-changes-the-run-ledger-and-their-files). An unreadable or newer file is set aside as `.unreadable`, and the store starts empty.

### What is held, and what is not

A trusted Park that is still the newest gear report counts beyond 2 s only while **all** of these hold, and only for a car that
is `on_change` or `undetermined`. The first one that fails gives the `GearHoldCode`:

1. It's still the newest gear report from any source.
2. The link has been continuously up since that report. A drop ends the hold, even if the same session returns.
3. Nothing showed movement since: no speed above zero, restriction flag or other gear, from any source, however old by now.
4. The link itself is alive: `onLinkAlive` within the last 2 s. Necessary, never sufficient.
5. Movement can be seen: the car declared or delivered speed or driving status in this connection, the sensor channel isn't
   lost, and not every movement sensor has failed since.
6. Trusted speed or driving-status readings kept arriving since the report, with no gap longer than the car's
   [movement-data limit](#the-movement-data-limit).

Conditions 2 and 4 only show that the link is up. Conditions 3, 5 and 6 show that we'd still see the car start moving, which a
held Park depends on. After 5 or 6 fails, only a **new Park report** restores Park: the car could have shifted and moved unseen.

An untrusted Park is never held. Connecting to an already parked car isn't a parking event, and a held Park never fires a rule
twice.

### The movement-data limit

The limit is 10 s by default, 3 s to 10 min per car, and can't be turned off (`setMovementRequirement`; the app offers 5, 10,
30 and 60 s). 10 s tolerates a 1 Hz speed with several readings lost in a row. Only trusted speed or driving status counts:
not link liveness, night mode, the parking brake or untrusted readings. Narrowing the setting applies at once, and widening it
never revives a report that lapsed.

**The tradeoff:** a car that sends neither speed nor driving status while parked loses its held Park after the limit, and gets
it back only when it reports Park again. We don't know yet how often cars send these while parked; [gear
reports](../docs/DEVICE_CHECKS.md#gear-reports) lists what to record.

### Inputs the app feeds

**Stamp every input on the receiving thread, at receipt**, on the monitor's clock, and pass that time along. If you stamp when
you get round to processing, a hold lasts as long as your backlog. The app gives the monitor, its store and the engine one
`SystemClock.elapsedRealtime()` clock, the same one `:car` stamps receipts on.

A time in the future is refused, never clamped. The latest receipt wins, so arrival order doesn't matter. A reading from before
the current connection is never Park evidence and never shows that movement can be seen, but movement it shows still counts.

| Input | Feed it from | Effect |
| --- | --- | --- |
| `onLink(event, atMs)` | session lifecycle | A new connection resets everything but the movement latch |
| `onLinkAlive(receivedAtMs)` | **every** message from the head unit | Condition 4 only |
| `onSample(sample)` | the sensor channel's values | The evidence, the latch, learning |
| `onCarDataAlive(receivedAtMs)` | sensor-channel traffic only | The age of car data, for display. Never keeps Park |
| `onSensorChannelOpened(provided, atMs)` | the head unit opened the channel; what it offers | Declares availability, ends a lost state. After `LinkUp` |
| `onSensorAvailability(sensor, provided, atMs)` | one sensor accepted, rejected or reported in error | When no movement sensor is left, a hold ends at once |
| `onSensorChannelLost(reason, detail, atMs)` | the channel closed, was refused, or a required sensor wasn't started | Ends any hold at once |

`monitor.recheck().gear` (`GearExplanation`) says why Park is or isn't held: the mode and where it's from, the hold code and
its sentence, and the ages behind them.

### Residual risks

How long a **wrong** `VerifiedPark` can last, from the moment the car starts moving. W is the movement-data limit. These bounds
feed the open questions on the [movement timeout](../DECISIONS.md#1-movement-timeout), [on-change gear
reports](../DECISIONS.md#2-gear-reports) and [slow receivers](../DECISIONS.md#12-slow-receivers). The published flow can lag
0.5 s more, because `CarCoordinator` refreshes the monitor that often. Every action rechecks at once.

| Risk | Wrong Park lasts |
| --- | --- |
| The sensor channel stalls silently while the link lives, or only speed and status stall | at most W after the last speed or status reading |
| The channel closes, or every movement sensor fails, and the app reports it | 0 for a held Park; a report under 2 s old lapses within 2 s |
| No movement signal at all | at most 2 s; never held |
| A periodic car not classified yet, one Drive report lost | one cadence, or until a speed above zero |
| A periodic car slower than every 15 s, never classified | until speed or Drive is reported, at most W |
| An on-change car's shift out of Park is lost | until a speed or restriction reading; at most W if those stall too |
| The app's worker is busy | 2 s, whatever the delay, because receipts are stamped on arrival. Not covered: time a message waits before `:link`'s reader stamps it |
| A batch of an earlier connection is handled late | 0 |
| The learner is wrong | wrongly periodic: Park lapses after 2 s. Wrongly on-change: as an undetermined car |

Within W of its last reading, a channel that has stalled looks the same as a parked car that's quiet. W can't be 0 for a car
that doesn't repeat its gear. A shorter W narrows the window but makes a quiet parked car lose its Park sooner.

Also: a car that never reports its gear at connect is `Unknown` until the first shift. A drive with less than 30 s of silence
about the gear teaches nothing. A negative speed isn't movement here; `:car` passes the absolute value.

## Triggers and arming

`BecameParked` ("whenever I park") fires when the decision becomes `VerifiedPark` **after `Driving` was seen earlier in the
same session and since the rule last fired**, and Park has lasted 1 s. A stop at a light is never Park. A sensor gap neither
fires nor disarms, but restarts the dwell. A new session starts disarmed, and so does a rule that was just approved, resumed or
edited.

`StartedDriving` fires when the car first moves in a session (speed above zero or its restriction flag). It doesn't need a
confirmed Park first, because some cars never confirm one. To fire again it needs 1 s of verified Park. A gear other than Park
isn't a start on its own, since a manual car stands in neutral.

| Trigger | Fires | Needs a car |
| --- | --- | --- |
| `SignalCrossed`, `SignalSwitched(signal, on)` | when a reading crosses a value or switches; armed by the opposite in this session | yes |
| `CarConnected` | once at the start of a session; a dropped link that comes back is the same session. A rule that asks something about the car waits up to 10 s for the car to say it | yes |
| `CarDisconnected` | when a session ends for good; its conditions ask about the car as it was last seen | no |
| `TimeOfDay(minuteOfDay, days)` | at that local time, up to 10 min late; later is recorded as `MISSED` and not made up | no |

Without a car, a rule runs under a key of its own for that stretch. The host has to step the engine for a time of day; `:app`
does so every 15 s while such a rule is on.

`TriggerWatch` waits for a trigger without an automation, as the app's reminders do ("when I park"). It needs no approval and
keeps no record.

## Rules and approval

A rule is a trigger, up to four conditions, one to five actions, and whether it is for one time. All conditions must hold when
the trigger fires; there is no "or" and no formula. The stored rule, the assistant's tool, the editor and the approval text all
use these three:

| `Condition` | Holds | Else |
| --- | --- | --- |
| `While(PARKED)`, `While(DRIVING)` | while the [decision](#the-park-rule) is `VerifiedPark`, or `Driving`. `Unknown` and `OffTrip` are neither. Asked again right before each action | `POLICY_RESTRICTED` |
| `Between(from, until, days)` | from one local time up to another, on some days. A span that passes midnight belongs to the day it begins on | `CONDITION_FALSE` |
| `Level(signal, direction, level)` | while a trusted, fresh reading is above or below the level, in the signal's own unit | `CONDITION_FALSE`; `CONDITION_UNKNOWN` if it is missing, too old or untrusted |

`RuleValidator` refuses what could never run (parked when you start driving) or is said twice (other times for `TimeOfDay`).
`RuleDraft` is a rule with parts still missing; `missing` says which. `RuleWords` puts signals and conditions into words.
`ActionExecutor.check(action)` says before approval whether an action can run here.

Approval is bound to the definition (trigger, conditions, actions, once), so any edit un-approves. `approve(id, fingerprint)`
takes the fingerprint of the preview that was shown. A rule for one time (`once`) pauses itself right before its first run. At
least a minute lies between two runs of a rule.

Each firing claims `ruleId/sessionId#edge` in the ledger before anything runs. An executor gets `ActionPosition.requestId` (`ruleId/sessionId#edge/index`), the same on a replay, as
its idempotent request id.

| Actions | `RunStatus` | Next |
| --- | --- | --- |
| all `Done` | `EXECUTED` | |
| all carried out, at least one `Partial` (reduced, or not confirmed yet) | `EXECUTED_REDUCED` | counts as having run: never repeated to finish the job |
| some ran, then a `Failed` or a policy stop | `PARTIAL` | the rest is not run |
| the first failed | `FAILED` | |

`AutomationEngine.explain(id)` gives a rule's last firing and what it waits for.

## Fixture format (`src/test/resources/timelines/*.timeline`)

One event per line, synthetic data only. Offsets are milliseconds from the start.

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

`TimelinePlayer` replays into a store, monitor and engine you already have, as the debug build's simulated drive does. With a `ManualClock`,
`advanceTo` and `runTo` move the time; with a clock that runs by itself, call `pump()` from your own ticker.

## Storage: rule changes, the run ledger and their files

All files go through `StoreFiles`, which `:app` and `:assistant-android` use too. `replace()` writes `<name>.tmp`, forces it to
storage and renames it over the file, so a crash leaves the old file or the new one. A leftover `.tmp` is never read.

**Rule changes are written before they take effect.** If the write fails, the engine returns `RuleChange.NotSaved`:

| Change | When the write fails |
| --- | --- |
| propose, approve, resume, an edit that keeps its approval | not made; the page offers Retry |
| pause, delete, an edit that takes an approval away | made in memory anyway, so the rule stops now; `hasUnsavedRules` is true until a write works, and a restart before that undoes it |

An unreadable rule file is moved aside to `rules.json.unreadable` (then `-2`, `-3`; an earlier copy is never replaced) and the
app starts with no rules. If it can't be moved, every save is refused so nothing overwrites it.

**An unreadable run ledger** is kept the same way and replaced by an empty one that records a `HistoryLoss`. The loss counts as a
run of every rule at that time, for the cooldown, until the rule has a newer run. If the file can't be read, is over 8 MiB, or recovery can't be written, the original stays and every claim is refused.

A run interrupted before it acted becomes `HELD_BACK`, and one that may have acted becomes `FAILED`. Neither is retried.

**What is kept** (`RunRetention`): the last 50 records, all unfinished ones, and per rule the latest one plus what the cooldown
and claims need. Claims go strictly up per rule and session, so even a removed number can't be used again. Above
1,024 retained records new claims are refused.

**Cooldowns across a reboot** ([question 13](../DECISIONS.md#13-cooldowns-and-retention)). Records are stamped on the monotonic
clock, which starts again at every boot, so each claim also gets the boot (`bootId`) and the wall clock from an injected
`BootClock`.

| The rule's latest run was | Elapsed time is |
| --- | --- |
| in this boot | the monotonic difference |
| in another boot | max(this boot's uptime, wall now - wall then), at most the cooldown |
| of unknown boot, stamp not in the future | the monotonic difference |
| of unknown boot, stamp in the future | uptime only, or nothing without one |

So after a reboot, moving the clock forward can end a cooldown early, but moving it back can't take uptime away. If there's no
trustworthy time, the rule waits.

**When the ledger can't be used:** stop the automation and read the reason. Don't clear app data, restore an older ledger or put a
`.tmp` in its place. Check what happened for a `FAILED` run with `INTERRUPTED`. Unreadable copies are private, so keep them out
of logs and shared evidence. If the file is too large and finishing runs doesn't shrink it, it needs a reviewed migration.

## Adding a signal

Add one descriptor and use that registry. The store, triggers, conditions and the timeline parser pick it up:

```kotlin
val registry = SignalRegistry.standard().with(
    SignalDescriptor(SignalId("coolant_temp"), "Coolant temperature", ValueKind.NUMBER, SignalUnit.CELSIUS, freshnessMs = 30_000),
)
```

Safety-relevant signals can't stay fresh for more than 5 s. Set `onChange = true` for a signal that cars send only when it
changes (night mode, fuel, outside temperature, odometer): the store then keeps the last value while the link is up and the
sensor channel isn't lost. Speed, gear, parking brake and driving status can never be marked this way.

In the app, add it to `StandardSignals`: the assistant's `vehicle_reading` and the automation editor then offer it under its label. `:assistant`'s `ExtensibilityTest`
adds one and has it read, known and unknown.

To feed a real source, call `DrivingMonitor.onSample`. Whoever wires the provider decides its `trusted` flag.
