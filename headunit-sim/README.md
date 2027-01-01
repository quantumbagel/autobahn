<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:headunit-sim`: a car without a car

This is a pretend head unit. It speaks the real protocol, encryption included, so the phone side can't tell the
difference. The tests use it, and so does the simulated car in debug builds. It's never in a release.

A test that passes here doesn't mean that a real car works. We wrote the simulator and the phone side from the same
notes, so they can share a mistake. To catch some of those, it has two characters. **Bench-like** is the polite
default. **Real-shaped** behaves the way one real car did: it grants the screen late, never confirms codec
configurations, sends messages nobody asked for, and lets go of the Talk key without telling you. Everything in it is
made up except the behavior, and [link/PROVENANCE.md](../link/PROVENANCE.md) says where that's from.

## Start here

In [the main package](src/main/kotlin/dev/quantumbagel/autobahn/headunit/), `SimulatedHeadUnit` is the car. You tell
it what to do and read what it got. `HeadUnitProfile` is its shape: screen, keys, touch or a knob. `HeadUnitBehavior`
is its character, and `HeadUnitFaults` is what goes wrong.

Everything is a field, so you get a new car with `HeadUnitProfile.WIDE.copy(ackWindow = 1)`, and a difficult one with
`.realShaped()`.

## Write a test

```kotlin
@Test fun tapReachesTheApp() = runTest {
    val link = MemoryLink.pair()
    val clock = MonotonicClock { testScheduler.currentTime }
    val sim = SimulatedHeadUnit(link.headUnit, HeadUnitProfile.WIDE, HeadUnitFaults(), clock)
    val session = CarSession(link.phone, identity, clock = clock)   // a certificate for tests, see TestSupport.kt
    sim.start(backgroundScope); session.start(backgroundScope)
    // ... send a frame from the phone's side
    sim.awaitRecord { it.videoFrames.isNotEmpty() }
    sim.tapFrame(300, 400)                    // in pixels of the frame
    sim.replay(SensorTimeline.SHORT_DRIVE)    // park, drive, park
    session.stop()
}
```

It runs on virtual time. [TestSupport.kt](src/test/kotlin/dev/quantumbagel/autobahn/headunit/TestSupport.kt) has the
whole setup, with a dashboard to tap on. Run your test against both characters with `SimFlavor`, as
`CounterRoundTripTest` does, unless it's about one of them.

Besides taps you can send keys, sensor readings, microphone sound or any raw message. You can also make the car go
silent, pull the cable, or cut the connection in the middle of a frame. `record()` has everything the phone sent.

```sh
./gradlew :headunit-sim:test
```

## Run it on your computer

```sh
./gradlew :headunit-sim:runSimulator --args="--port 5277 --profile wide"
adb reverse tcp:5277 tcp:5277
```

Then open `:car`'s test screen in a debug build and choose TCP. No button in the app leads there, so start
`CarBench.launchIntent(context)` from your own code. The simulator waits for video, taps the middle, says goodbye and
prints `RESULT: PASS` or `FAIL`. It gives up after a minute if nobody connects, and only listens on your own computer.
Try `--profile real-shaped`, or `--no-focus`, `--silent-from STAGE`, `--hang-up-at STAGE`, `--reject-identity expired` and
`--ask-version 6.1` to see how the phone copes. `TcpRunner.kt`
lists the other options.

The certificate generator here (`ThrowawayIdentity`) is for tests only. It's in this module so that a release can't
contain it, even by accident.
