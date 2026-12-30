<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# `:headunit-sim` — a simulated head unit

[What has been tested](../docs/TESTED.md) is tracked in one place.

The simulator is for debug builds and tests only, never a release. It has two behaviours. Bench-like implements the
receiver side from the same notes the phone side was written from, so it cannot show a mistake the two share.
Real-shaped is derived from the earlier project's evidence about one car (structure and behaviour only, every value
synthetic; [sources](../link/PROVENANCE.md)). Other cars differ in ways neither can show.

`SimulatedHeadUnit` speaks the real wire protocol (framing, TLS 1.2 client, every message `:link` uses) over any
`LinkTransport`, so input reaches the phone through the real session. Its TLS identity is a throwaway self-signed
certificate generated in memory at start-up (`SimIdentity`). It accepts any phone certificate unless told to refuse.

The generator itself, `ThrowawayIdentity` (`@TestingOnly`), lives in this module so that no release build contains it.
It keeps the package name it had in `:link`, `dev.quantumbagel.autobahn.link.testing`.

## Where to look

- [headunit/](src/main/kotlin/dev/quantumbagel/autobahn/headunit/) contains the receiver, its profiles, fault behavior,
  sensor timelines and `TcpRunner`. The phone side lives in [`:link`](../link/README.md).
- [link/testing/](src/main/kotlin/dev/quantumbagel/autobahn/link/testing/) contains only the throwaway identity generator.
- [src/test/](src/test/kotlin/dev/quantumbagel/autobahn/headunit/) exercises both ends of the session, including
  reconnects, hostile peers and a dashboard tap round trip. Run `./gradlew :headunit-sim:test` from the root.

## Run the loopback TCP runner

```sh
./gradlew --offline :headunit-sim:runSimulator --args="--port 5277 --profile wide"
```

It listens on **127.0.0.1 only**, waits for a phone to connect and sends the version request. For each connection it
waits for video, taps the picture's centre, holds 2 s, says goodbye and prints `RESULT: PASS` or `FAIL`. PASS means the
service list was requested, at least one video frame arrived and the goodbye was orderly. The exit code is 0 only if
every connection passed.

Options: `--profile wide|compact|wide-no-home|wide-no-touch|real-shaped`, `--connections N` (serve N reconnects in a row), `--accept-seconds`,
`--stream-seconds`, `--hold-ms`, `--no-tap`, and faults `--silent-from STAGE`, `--reject-identity tls|auth`,
`--no-focus`, `--no-ack`, `--no-key-binding`.

A debug build on a phone reaches it through `adb reverse tcp:5277 tcp:5277` and a
`StreamTransport.of(Socket("127.0.0.1", 5277))`.

## Profiles

| Preset | Frame | Margins | Picture | Touchscreen | dpi | Keys |
| --- | --- | --- | --- | --- | --- | --- |
| `WIDE` | 1920×1080 | 176 / 360 | 1744×720 at +88+180 | 1744×720 | 240 | BACK, HOME, SEARCH, media, MEDIA, NAVIGATION |
| `COMPACT` | 800×480 | 0 / 0 | 800×480 | 800×480 | 160 | same |
| `WIDE_NO_HOME` | as `WIDE` | | | | | the key list from the notes, which has no HOME |
| `WIDE_NO_TOUCH` | as `WIDE` | | | none | | a knob (`ROTARY_CONTROLLER`), its four tilts and its press, BACK, HOME, SEARCH, next, previous |

`WIDE_NO_TOUCH` is a guess at a head unit without a touchscreen, not taken from one. `sim.turn(2)` turns its knob two
steps to the right (one relative input report), `sim.key(...)` tilts and presses it; the runner does both instead of a tap.

Each profile also carries a synthetic `identity`: what the head unit says about itself in service discovery (make,
model, year, head-unit make/model, software build/version, display name). The names are made up ("Testmark", "Simhead"),
with a different model per preset, so tests can tell two simulated cars apart and check per-car keys. `identity =
HeadUnitIdentity()` is a head unit that says nothing.

`SensorTimeline` scripts a drive's readings, including fuel, odometer and outside temperature. All are synthetic and in
the layout `:link` assumes, which a real car may not use.

Everything is a `HeadUnitProfile` field (ack window, protocol version, audio sinks, microphone format, sensors, service
ids, touch convention, behaviour), so `WIDE.copy(ackWindow = 1)` gives you a new head unit.

## Two behaviours: bench-like and real-shaped

`HeadUnitProfile.behavior` is a `HeadUnitBehavior`. `BENCH_LIKE` is the simulator's original behaviour, the default of
every preset above and what the `:car` and `:app` instrumented tests use by default. `REAL_SHAPED` behaves as one car
did in the earlier project's evidence. `profile.realShaped()` gives any shape that behaviour, and the preset
`HeadUnitProfile.REAL_SHAPED` is `WIDE_NO_HOME.realShaped()` with a longer (synthetic) sensor list:

| | Bench-like | Real-shaped |
| --- | --- | --- |
| Version request | 1.7 | 4.1 |
| Video codec in the service list | on the display's sink (field 1) | on each format (field 10) only; three formats (1920×1080, 1280×720, 800×480) |
| Other services and fields | none | Bluetooth-like, vendor-extension-like and other unused services, a guidance sink, top-level field 16 and the head-unit info block 17 (all synthetic) |
| Service ids | 1 to 5 | spread out (2, 6, 11, 26, 27, 40+), none the car's own |
| Codec configuration | acknowledged | never acknowledged |
| Video acknowledgements | carry the phone's session number | carry 0 |
| Windows | 4 | video 12, audio 20 (larger and different, as on the car; the values are synthetic) |
| Video focus | at once after the start | 1.5 s later (`focusDelayMillis`); `setVideoFocus` takes it away and gives it back |
| Auth complete | in the clear | encrypted, at once after the handshake (which form real units use is not known) |
| Microphone | answers with session 1, sends on regardless | answers with session 5 and sends the next piece only after an acknowledgement carrying 5 (a window of one) |
| Talk key (SEARCH) | down and up | down only, never an up |
| Unasked messages | none | an audio focus loss and an unknown control id after the service list, an unknown id on the display once it is open, an audio underflow after the first audio |

`HeadUnitRecord.audioFocusRequests` lists the audio focus the phone asked for; `duckingFocusGrant` answers a request to
play while the car lowers its own audio differently from the others.

Every option is a `HeadUnitBehavior` field and can be set alone (`BENCH_LIKE.copy(ackCodecConfig = false)`).
`acceptsEveryFormat` is off in both; it accepts all the offered formats, so the phone chooses.

A session test that does not depend on one behaviour should run against both, with `SimFlavor` and JUnit's
`Parameterized`, as `CounterRoundTripTest` does. `RealShapedProfileTest` runs one session through all of the real-shaped
behaviour at once.

## Write a scripted scenario (in-process, virtual time)

```kotlin
@Test fun tapIncrementsTheCounter() = runTest {
    val link = MemoryLink.pair()
    val clock = MonotonicClock { testScheduler.currentTime }
    val sim = SimulatedHeadUnit(link.headUnit, HeadUnitProfile.WIDE, HeadUnitFaults(), clock)
    val session = CarSession(link.phone, myImportedTestIdentity, clock = clock)
    sim.start(backgroundScope); session.start(backgroundScope)
    sim.awaitRecord { it.videoFrames.isNotEmpty() }           // after the phone sends a frame
    sim.tapFrame(300, 400)                                    // frame pixels → touchscreen units
    sim.key(KeyCode.BACK)
    sim.replay(SensorTimeline.SHORT_DRIVE)                    // park → drive → park, through the real link
    session.stop()
}
```

**Script:** `tapFrame(x, y)`, `tapTouch(x, y)`, `touch(action, index, pointers)`, `drag(from, to)` (multi-finger),
`key(code, holdMillis, longPress)` (down only for a key in `keysWithoutRelease`), `keyDownOnly(code, longPress)`,
`sendSensors(batch)`, `sendMessage(channel, id, body)` (anything, as given), `replay(SensorTimeline)`, `injectMicrophone(pcm)` (only
while the phone has it open), `setVideoFocus(granted)`.

**Observe:** `record()` / `awaitRecord { … }` give a `HeadUnitRecord`: every message in order (`messages`), video
frames with kind (config / keyframe / delta from NAL types), size, timestamp and SEI text, acks sent, audio received,
bound keys, microphone and sensor requests, goodbyes, and `firstFrameAfterVersionRequestMillis` (the bench's
"first frame" figure, by the simulator's clock). `onSound` gets each piece of the phone's sound as it arrives.

**Faults:** at start (`HeadUnitFaults`): `rejectIdentity` (TLS alert or auth status −3), `silentFrom` a stage,
`grantFocus = false` (the phone then waits, with no deadline), `acknowledge = false`, `answerKeyBinding = false`,
`answerPings = false`, `answerDisplaySetup = false` (L09), `serviceListAppend` / `serviceListReplace` (odd or unreadable
service lists), `unknownBeforeVersion`. At run time:
`goSilent()`, `stopAcknowledging()` / `resumeAcknowledging()`, `stopAnsweringPings()` / `resumeAnsweringPings()`, `cutMidFrame()`, `unplug()`, `sendMalformedFrame()`, `sendLate(kind)` (stale
ack, unopened channel, duplicate auth or binding), `shutdownPolitely()`. Reconnects: run a new simulator per
connection (`--connections N` on the runner). `MemoryLink` adds pause, drop, hold-for-late-delivery and mid-frame cuts.

The phone-side test harness (`src/test/.../TestSupport.kt`) shows the full wiring to `HeadlessDashboard` from `:core`.
Its synthetic encoder puts the dashboard state in each frame's SEI, which is how the counter round trip is checked from
the receiver's side.
