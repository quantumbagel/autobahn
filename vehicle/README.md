<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:vehicle`: is the car parked, and what happens then

This module reads what the car says about itself, decides whether it's parked, and runs automations such as "whenever
I park, open my music". Nothing here can control a car. It's plain Kotlin without Android.

It doesn't restrict the person either. Driving blocks nothing they ask for. We only need to know for automations and
to show it.

## Start here

In [the main package](src/main/kotlin/dev/quantumbagel/autobahn/vehicle/):

- `signals/SignalRegistry.kt` lists the readings we know, and `SignalStore` keeps the latest of each with its age.
- `policy/DrivingPolicy.kt` decides. It's a pure function, with the whole table in its comment.
- `policy/DrivingMonitor.kt` is what the app feeds and asks.
- `automation/AutomationRule.kt` shows what a rule can say. `AutomationEngine` runs the rules, and `RunLedger`
  remembers what ran.

A reading comes from `:link` with the time it arrived. `:app`'s `CarVehicleLink` hands it to
`DrivingMonitor.onSample`, and the policy makes a decision from everything that's fresh. At each `step`, the engine
looks whether a rule's trigger has just come true. If so, it writes that into the ledger first, and then runs the
actions.

## The Park rule

A decision is `VerifiedPark`, `Driving`, `OffTrip` (no car) or `Unknown`. **Unknown is never Park.**

Anything that suggests movement counts, whoever says it: speed, a gear other than Park, or the car's own restriction
flag. Park needs a source we trust. That's the gear, or for a car that reports no gear, the parking brake together
with zero speed. Readings count for two seconds. Standing still isn't Park, and neither is missing data.

Park also has to be reported *after* the last movement. Once the car has moved, an old Park never counts again.

If the connection drops, we don't know. Only `SurfaceReleased`, when our picture is really off the car, leads to
`OffTrip`.

### What is held, and what is not

Some cars send the gear only when it changes. With the two seconds above, they'd stop being parked right after you
park. So `GearLearner` watches how a car behaves, and for these cars, and for ones we don't know yet, Park is held for
longer.

It's held only while we would notice the car driving off: the link is alive, nothing has moved, and speed or driving
status keeps coming in. If those stop for 10 seconds (the user can change that for each car), Park is gone until the
car reports it again. `GearHoldCode` tells you which condition failed.

### Residual risks

The price is that we can be wrong for a while. Say a car pulls away just when its sensor data stops, without the
connection breaking. We'd then still believe in Park for up to that limit. A car that sends no movement data at all is
never held, so there it's two seconds at most. And a quiet car can lose a Park that was real.

We don't know yet how often real cars send these readings while parked. That's an open question in
[DECISIONS.md](../DECISIONS.md), and [the device checks](../docs/DEVICE_CHECKS.md) say what to write down if you have
a car.

## Automations

A rule is one trigger, up to four conditions and up to five actions. All conditions have to be true. There's no "or".

Nothing runs before the user has said yes to it, and that yes is for exactly what they saw: pass `approve` the
fingerprint of that preview. For a rule somebody makes by hand, Save is that yes. Change the trigger, a condition or an
action and the rule needs a new one. Saving a change keeps a paused rule paused. A stale draft
cannot overwrite a newer edit. Each new rule has its own identity even if it reuses an old name.
Undo and queued work check that identity, and a pause or deletion cancels pending actions.

A one-time rule pauses after its attempt, including a failed attempt. Time triggers need Autobahn
to be running. A route action keeps the chosen destination across a rename. If you replace or
remove the place, choose it again in the rule. Older actions that only saved a name also need this step.

Triggers fire when something *becomes* true. Connecting to a parked car isn't parking, and "whenever I park" fires
only after we've seen the car drive. A rule that was just approved waits for the next time too. At least a minute lies
between two runs of a rule.

`:vehicle` doesn't know what an action does. That's up to whoever implements `ActionExecutor`. When somebody asks why
a rule didn't run, `AutomationEngine.explain(id)` has the answer.

## Storage: rule changes, the run ledger and their files

Files are written through `StoreFiles`: into a temporary file first, then renamed, so a crash leaves the old one or
the new one.

A change to a rule is saved before it counts. If saving fails, a new or resumed rule doesn't start. Pausing and
deleting work anyway, because somebody wants it to stop, and `hasUnsavedRules` says that it isn't on disk yet.

`RuleBookJson` in `RuleBook.kt` reads each rule by itself. One with an action or a trigger that we don't know is kept as
it is and written back with the next save. One with an unknown field runs only if the rest is exactly what was approved.
If you add a field to a trigger, a condition or the definition, give it a default and
`@EncodeDefault(EncodeDefault.Mode.NEVER)`. Otherwise every approval is gone after the update, and `RuleBookTest` fails.

A run that was cut off is never tried again, since we can't know how far it got. If the ledger can't be used, no
automation runs. A damaged file is moved aside as `.unreadable`. Don't "repair" a ledger by putting an older one in
its place, or rules may run twice.

The minute between two runs also counts after the phone restarts. We then go by its clock, so setting that forward can
end the wait early.

## Adding a signal

Add a `SignalDescriptor` to `StandardSignals` in `signals/SignalRegistry.kt`:

```kotlin
SignalDescriptor(SignalId("coolant_temp"), "Coolant temperature", ValueKind.NUMBER, SignalUnit.CELSIUS, freshnessMs = 30_000)
```

Triggers, conditions, the assistant and the automation editor then know it by its label. Set `onChange = true` if cars
send it only when it changes. That's not allowed for the signals that decide Park.

It stays unknown until somebody delivers it. For a reading from the car, map the message in `CarSignals.samples`, in
`:app`'s `CarVehicleLink.kt`. If no car can send it yet, add it to `ReadingSupport.NEVER`, so that nobody is offered a
rule that can't run. The source you pass says whether it's trusted, so think about that one.

## Test it

```sh
./gradlew :vehicle:test
```

Nothing waits for real time. The tests replay made-up drives from [text files](src/test/resources/timelines/), one
event a line:

```text
@format autobahn-timeline 1
@name drive then park
0 link up s1
0-9000/1000 gear drive car       # every second from 0 to 9 s
9000 speed 0 car
10000 gear park car
```

`Timeline.kt` in `src/testFixtures` explains the rest.
[ParkEdgeReplayTest](src/test/kotlin/dev/quantumbagel/autobahn/vehicle/automation/ParkEdgeReplayTest.kt) is the place
to add a parking case.

## Things to watch out for

- Stamp readings when they arrive, with the same clock the monitor uses. In the app that's
  `SystemClock.elapsedRealtime()`. `System.nanoTime` stops while the phone sleeps. If you stamp them when you get
  round to them, Park is held for as long as you were late.
- Call `monitor.recheck()` right before you act on a decision. The published one can be half a second old.
- "The link is alive" doesn't mean that we'd see the car move. Never use it as proof of Park.
- Every answer has a code and a sentence. Branch on the code. Codes are never renamed, because files and logs hold
  them.
- Losing the link for a moment doesn't start a new session, and its rules don't start over.
