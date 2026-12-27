<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# `:link` — the car link

> **Nothing here has been run against a real head unit.** Every session test runs against `:headunit-sim` and is
> **simulated**, in two behaviours. *Bench-like* was written from the same notes as this module, so the two agree by
> construction. *Real-shaped* is derived from the earlier project's evidence about **one** car (structure and behaviour
> only, every value synthetic); it is not a car. A simulator pass is **not** evidence that any car accepts this code.
> USB and TLS against a real head unit are **implemented but unverified**. A production head unit also needs an
> authorized projection identity, which an ordinary app cannot make (**blocked** without it). See [transport and the
> conditions for JNI](../DECISIONS.md#transport), [protocol sources](PROVENANCE.md) and the [release
> blockers](../STATUS.md#release-blockers).
>
> **Changed after the projection review (2026-12, all simulated):** versions 1 to 4 are accepted (the car sent 4.1). A
> display that names its codec only on each format is found. Service lists are read leniently, with the head-unit info
> block. Codec configuration is outside the acknowledgement window and timer, and acknowledgement session numbers are
> not checked. There is no deadline for the car's video focus. The microphone is acknowledged under the car's number. An
> encrypted auth complete is never refused. Guidance-only audio focus is not taken for media. The car's text is kept out
> of `toString()`.

Pure Kotlin/JVM (no Android imports, no JNI; runs on Android 10+). It depends only on kotlinx-coroutines. Run the tests
with `./gradlew --offline :link:test :headunit-sim:test`.

The protocol tests run the production decoders on independent byte-level fixtures, so encoder and decoder cannot agree
by construction. The fixtures (`src/test/resources/fixtures/headunit/*.hex`) are annotated hex written from the
documented field numbers by `src/test/fixtures/make_headunit_fixtures.py`, which has its own encoder. Every value is
synthetic.

**No test identity in this module's main code.** The self-signed certificate generator `ThrowawayIdentity`
(`@TestingOnly`) lives in `:headunit-sim` (debug builds only) and keeps its original package,
`dev.quantumbagel.autobahn.link.testing`. A release build of the app therefore cannot contain it. This module's tests
carry a copy in `src/test`, and a `:headunit-sim` test fails if the two differ.

**A self-made certificate** for the user comes from `secure/SelfMadeIdentity` (simulated: `SelfMadeIdentityTest`, and a
whole session in `SessionFactsTest`): RSA-2048, X.509 v3, SHA-256, not a CA, valid ten years, with the fixed subject and
issuer `CN=Self-made phone certificate`. The subject is deliberately not a parameter. Both generators share the small
encoder `secure/Der`. No production car is known to accept such a certificate; whether a given receiver does is
**implemented but unverified**.

## Package map (`dev.quantumbagel.autobahn.link`)

| Package | Main types | Role |
| --- | --- | --- |
| `wire` | `Frame`, `FrameDecoder`, `Fragmenter`, `Reassembler`, `FrameLimits`, `ProtoWriter`, `ProtoReader`, `WireError` | Frame header and flags, fragmentation/reassembly with caps, minimal protobuf |
| `message` | `ControlId`, `MediaId`, `InputId`, `SensorId`, `KeyCode`, typed messages, `ServiceDiscoveryResponse`, `HeadUnitIdentity` | Every message in the session, encode/decode; the car's make/model/year and head-unit details from discovery (`ServiceDiscoveryResponse.identity`, `carKey()`), all nullable and never printed by `toString()` |
| `secure` | `IdentityImporter`, `ProjectionIdentity`, `IdentityResult`, `SecureChannel`, `SecureChannels`, `PeerCertificatePolicy` | User identity import/validation; TLS 1.2 over `SSLEngine` inside protocol messages |
| `transport` | `LinkTransport`, `StreamTransport`, `MemoryLink` | Byte paths: blocking streams (USB fd, TCP) and a controllable in-memory pair |
| `wireless` | `WirelessSetup`, `WirelessOffer` | Blocking phone-side WPP on caller-owned RFCOMM streams, before projection TCP |
| `session` | `CarSession`, `CarEvent`, `SessionConfig`, `VideoFormat`, `MessageIo` | The phone-side session engine |
| `state` | `LinkMachine`, `LinkState`, `LinkEvent`, `LinkEffect`, `Diagnosis`, `DiagnosisCode`, `ReconnectPolicy`, `LinkController`, `AccessoryPort` | Pure reducer, diagnosis codes, the app-facing driver |
| `timeline` | `LinkTimeline`, `Mark`, `TimingSummary` | Startup marks, intervals, median/p95 |
| `geometry` | `ProjectionGeometry`, `PicturePlacement`, `TouchMapper`, `TouchCheck` | Picture inside the frame; car touch units → UI pixels; what taps on known marks say about them |

## Wireless setup (WPP, before `CarSession`)

**Simulated** with synthetic JVM byte streams in `WirelessSetupTest`, not `:headunit-sim` or a vehicle. Factory
wireless compatibility, including the 2026 Accord, is **deferred**. WPP and the projection session use different
framing, message ids and versions. This package does not pair, join Wi-Fi, connect TCP or start projection.

1. Give `WirelessSetup(input, output)` the connected Bluetooth streams for one attempt. Call `negotiate()` once on
   a blocking reader. It answers optional version requests (majors 1, 4, 5, 6; minor 0–65535; legacy empty request
   means 1.0), asks for network info on start unless already received, and handles inbound pings. Unsupported
   versions get status −1 and a `ProtocolException`. It returns only after both endpoint and network are valid.
2. Transfer the **sole** reader to `servePings()` while joining and during projection. It answers timestamp pings,
   ignores unrelated frames, returns on clean frame-boundary EOF and throws on truncation, rejection or a fresh
   setup message. Do not keep using a stale offer. There is no periodic phone-originated ping or reader thread here.
3. Once Wi-Fi is actually joined, call `connected()` once from the join path. It sends start response then
   connection status (both success) without a pong between them. Only then dial `address:port` **as TCP client**
   on the selected car network. Use that stream for the existing `CarSession`; neither TLS roles nor projection
   identity requirements change. On join failure call `failed()` instead (best-effort network unavailable, −11).
   It cannot undo success. A partial write is terminal: discard the connection, do not retry on that stream.
4. The caller owns timeouts, cancellation, stream closure, error propagation between threads, retry and handover.
   All calls can block, including flush in `failed()`. Closing a stream may cause `IOException` rather than EOF.
   Malformed input gives `ProtocolException`, truncated input `EOFException`; invalid lifecycle calls can throw
   `IllegalStateException`. Discard the instance after a failure. Never run two readers.

`WirelessOffer` holds sensitive strings (`ssid`, nullable `bssid`, `passphrase`, `address`) and `port`. It redacts
`toString()`, but its properties are **not** safe to log, serialize or retain. Input payload buffers are cleared;
JVM strings cannot be wiped. No network values or peer text are included in protocol diagnostics.

Limits: 4 KiB per payload and 64 frames through negotiation (including pings); no total frame limit in the serving
loop. Only explicit WPP WPA2-Personal mode 8, 1–32 UTF-8 byte SSID without controls, 8–63 printable ASCII passphrase,
optional nonzero unicast colon-hex BSSID, canonical RFC 1918 dotted IPv4 and port 1–65535. No DNS or fallback security.
Without a subnet mask we conservatively exclude `.0` and `.255`; a private address does **not** prove the host is
on-link or trusted. The caller must restrict routing to the selected local network and verify reachability there.

## Session sequence

| # | Phone (`CarSession`) | Head unit | Stage / mark |
| --- | --- | --- | --- |
| 1 | waits | `VersionRequest` (ch 0, clear) | `AWAITING_VERSION` / `VERSION_REQUEST` |
| 2 | `VersionResponse` echoing the request with status 0 for majors 1 to 4 (`SessionConfig.acceptedMajorVersions`; the bench sent 1.7, the earlier project's car 4.1); 0xFFFF and L04 for any other major; a truncated request is L14 | starts TLS | `HANDSHAKE` |
| 3 | TLS 1.2 **server** in `EncapsulatedSsl`, presents the user's identity, accepts any head-unit cert | TLS client | `SECURE_CHANNEL_UP` |
| 4 | — (the reader decrypts from before the phone's last handshake flight is written) | `AuthComplete` (0 ok, else refused), in the clear or encrypted | `AUTH` |
| 5 | `ServiceDiscoveryRequest` (encrypted from here on) | `ServiceDiscoveryResponse`; the display is the first main (or untyped) sink with an H.264 Baseline format, the codec named on the sink or on each format | `DISCOVERY` / `NEGOTIATION_DONE` |
| 6 | `ChannelOpenRequest` × display, input, media audio, microphone, sensors | `ChannelOpenResponse` each | `CHANNELS` |
| 7 | display `Setup(H.264)` → `Start(index)`; input `KeyBindingRequest`; audio `Setup(PCM)`; sensors one at a time | `Config(window)`, `VideoFocusNotification`, `KeyBindingResponse` | `DISPLAY` |
| 8 | `CarEvent.VideoReady` + `KeyframeRequested`; app sends `CodecConfig`, `Data` within the ack window | `Ack` per message, `InputReport`s, sensor batches | `STREAMING` / `DISPLAY_READY`, `INPUT_BOUND`, `CODEC_CONFIG_ACKNOWLEDGED`, `FIRST_FRAME_*` |
| 8a | video started, no focus yet (or focus taken away): no deadline, no picture, pings as in 9; `CarSession.awaitingVideoFocus` is true | its own screen (reverse camera, radio) | stays `DISPLAY` (or `STREAMING` with `videoFocused = false`) |
| 9 | pings after 10 s silence (`SessionTimeouts.keepaliveSilence`; `SessionTimeouts.withLivenessKeepalive()` makes it 0.5 s); `ByeByeRequest` on stop (2 s wait) | answers / may say goodbye itself | ended |

**What does not end a session** (simulated: `HealthySessionTest`).

- **A missing ping answer while anything else arrives.** The ping is sent again after the next silence.
- **A gap in the acknowledgements.** After 5 s (`SessionTimeouts.videoAck`) the outstanding pictures are forgotten and
  `CarEvent.KeyframeRequested` asks for a fresh start. One picture at a time is sent until something is acknowledged,
  then the car's own window applies again. This repeats until 20 s (`videoAckLost`) without any acknowledgement end the
  session as L10. `CarSession.acknowledgementGaps` counts the gaps.

A link that is really dead still ends within `keepaliveSilence + keepaliveAnswer` as L12 on a car that answers pings.

At step 7, only usable H.264 configurations allowed by the head unit are considered. Size preference and
receiver order still choose the geometry. Among identical frame dimensions, margins and density, the higher
advertised frame rate wins. A 30 fps receiver is never promoted to 60. The sender still obeys the receiver's
acknowledgement window; `:car` paces the encoded pictures before offering them.

**Per-car correction** (simulated: `PictureCorrectionTest`). `SessionConfig.correctionFor` is asked once, with the
service list, before the format is chosen. Its `PictureCorrection` replaces `touchConvention`, `marginSplit` and the
preferred size for that car. A size the car does not accept is ignored, and a lookup that throws loses only the
correction. `CarSession.useTouch` changes the touch reading while the picture is up. `CarSession.videoChoices` lists the
formats the car accepted.

## Diagnosis codes

| Code | Name | Meaning (sentence shown to the user is in `DiagnosisCode`) |
| --- | --- | --- |
| L01 | `ACCESSORY_NOT_OFFERED` | Android never handed over the accessory (or would not open it) |
| L02 | `PERMISSION_DENIED` | The user denied USB permission |
| L03 | `NO_VERSION_REQUEST` | Accessory open, the car never started the protocol |
| L04 | `VERSION_MISMATCH` | The car asked for a major version outside `acceptedMajorVersions` (1 to 4) |
| L05 | `IDENTITY_REJECTED` | TLS alert / handshake failure, or auth complete with an error status |
| L06 | `NO_IDENTITY` | No usable identity configured (missing or destroyed) |
| L07 | `TRANSPORT_FAILURE` | I/O error or stream cut inside a frame; carries the stage |
| L08 | `NEGOTIATION_STALLED` | The car stopped answering during TLS, auth, discovery or channel opens; carries the stage |
| L09 | `DISPLAY_NEVER_READY` | No display (the detail says what the service list lacks), refused display channel, or no display config |
| L10 | `FRAMES_NOT_ACKNOWLEDGED` | Pictures sent, nothing (or nothing more) acknowledged for 20 s, fresh keyframes included: blank-frame suspicion |
| L11 | `INPUT_NOT_WORKING` | **Hint only**: streaming but input never bound, or no touch yet in a car with a touchscreen |
| L12 | `HEAD_UNIT_SILENT` | Keepalive: a car that answered pings before sent nothing at all for 10 s after one |
| L13 | `HEAD_UNIT_ENDED` | The car said goodbye |
| L14 | `PROTOCOL_ERROR` | Malformed framing or an undecryptable record |
| L15 | `DETACHED` | Unplugged (detach always wins) |
| L16 | `STOPPED_BY_USER` | Stop pressed (or the session's scope was cancelled) |

Late, duplicate or stale messages never end a session; they are counted in `CarSession.ignored`.

Messages are read as protobuf reads them: a field whose wire type does not fit (a number sent as bytes, a string as a
varint) is skipped like an unknown field, so it reads as absent. In the service list:

- A service without an id, or whose own fields are not protobuf, is left out and counted
  (`ServiceDiscoveryResponse.skippedServices`).
- The head-unit info block (field 17, never its vehicle id 17/4) fills any identity part the top level leaves out.
- A list that is not protobuf at all ends the session at once as L14 ("service list unreadable: …") instead of stalling
  until L08.

**For a connection history.** These stay readable after the session ends:

- `CarSession.facts`: version asked for, the TLS offer's numbers, the service list.
- `CarSession.trace`: ids, sizes and times of the first 40 and last 20 messages, never contents.
- `Diagnosis.cause`: a fixed word and at most two protocol numbers.

`ServiceDiscoveryResponse.shape()` is the list without any text; for fields this code does not read, it gives only their
numbers (simulated: `SessionFactsTest`). Without a certificate, the session still answers the version request and waits
up to 3 s for the car's first TLS message to record what it offers, then ends as L06.

## What an untrusted peer can make the session hold

Until auth-complete, the head unit (or anything posing as a USB accessory) is untrusted. Everything that stores its
bytes has a limit. Going past one ends the session as `PROTOCOL_ERROR` (`WireError.TooLarge`, `Malformed` or
`LimitExceeded`) instead of allocating, except where the table says otherwise:

| Where | Bound (defaults) | On overflow |
| --- | --- | --- |
| Frame decoder | one frame (≤ 65 543 bytes) plus one transport read | (cannot overflow: two-byte length) |
| Reassembly (`FrameLimits`, unchanged: the largest inbound message in the earlier project's evidence is a service list of about 1 KB, and no real unit's inbound fragmenting is known) | 1 MiB per message, 2 MiB declared across unfinished messages, 2048 fragments held; empty fragments, a fragmented first fragment that already holds the whole total, and fragments out of order are refused | `PROTOCOL_ERROR` |
| Messages read, not yet handled (`QueueLimits.inboxMessages`) | 64 | the reader stops reading (the transport holds the peer back); nothing is dropped |
| Before auth-complete (`QueueLimits.messagesBeforeAuth`, `bytesBeforeAuth`) | 64 messages, 256 KiB | `PROTOCOL_ERROR` |
| Events waiting for the app's collector (`QueueLimits.pendingEvents`) | 1024 | further events dropped and counted in `ignored.eventsDropped`; `Ended` always delivered |

`HostileFrameTest` (random and adversarial frame streams against the reassembler) and `HostilePeerTest` (floods, empty
fragments and 150 random streams through a real session) test these limits.

## Sensors: per-type fate and car-data liveness

The phone asks for driving status, speed, gear, parking brake and night mode, then for fuel, odometer and environment
(outside temperature). It asks one at a time, and only for those the head unit offers. The last three are for display
only, so they are asked for last, and an unreadable one is dropped without the rest of its batch (`SensorBatch.fuel`,
`odometer`, `environment`). Their layouts are uncertain ([PROVENANCE.md](PROVENANCE.md)), so code that shows them must
check that the value is one a car could report.

Each sensor's outcome is a `CarEvent.SensorChannel(SensorChannelEvent)`: `Started(type)` when the head unit accepts the
start request, or `Unavailable(type, reason, status)`. This separates "this car provides no gear" (`Unavailable`) from
"gear is quiet" (`Started`, then no batch carries gear). The `SensorUnavailableReason` values are:

- `NOT_OFFERED`, `CHANNEL_REFUSED`
- `CHANNEL_UNANSWERED` / `START_UNANSWERED`: no answer within `SessionTimeouts.sensorStart`, 3 s; the next sensor is
  then asked for
- `CHANNEL_CLOSED`: the head unit closed the sensor channel mid-session; applies to every started sensor
- `START_REJECTED`: non-zero status
- `ERROR_REPORTED`

`CarSession.carDataReceived` (and the `onCarData` callback, also on `LinkController`) counts only what the head unit sends
on its own on the sensor channel: sensor batches and sensor error reports. It never moves for ping answers, video or audio
acknowledgements, or answers to the phone's own requests, unlike `messagesReceived`, which counts everything.

**Receipt times.** The reader stamps every message with the session's `MonotonicClock` when it is whole, before the
engine or any consumer sees it, and the time is carried through: `CarEvent.Sensors.receivedAtMs`,
`SensorChannelEvent.atMs` (the deciding message's receipt time, or the deadline instant for `*_UNANSWERED`),
`CarSession.lastReceivedAtMs` / `lastCarDataAtMs` (`StateFlow<Long?>`, never backwards), and the `ReceiptListener`
(`onMessageReceivedAt(count, receivedAtMs)`, `onCarDataAt(count, receivedAtMs)`; also on `LinkController(receipts = …)`).
`:link`'s default clock is `System.nanoTime`; `:car` injects `SystemClock.elapsedRealtime()` on Android.

## Plugging the app in

**Transport.** Wrap the accessory descriptor; closing the descriptor is what unblocks a read:

```kotlin
val pfd = usbManager.openAccessory(accessory)
val transport = StreamTransport(FileInputStream(pfd.fileDescriptor), FileOutputStream(pfd.fileDescriptor), onClose = { pfd.close() })
```

Each `writeFrame` is one `write()` of one frame (≤ 16 157 bytes); EIO/ENODEV count as the car going away.

**Identity.** Import what the user picked; keep only the `ProjectionIdentity`; zero the inputs; `destroy()` on removal.

```kotlin
when (val r = IdentityImporter().fromPkcs12(bytes, passphrase)) {
    is IdentityResult.Ok -> store(r.identity)          // r.warnings may hold ExpiringSoon
    is IdentityResult.Rejected -> show(r.problem.explanation)
}
```

**Reconnecting.** `ReconnectPolicy` (simulated: `ReconnectAfterDropTest`): after a drop of a connection that was up,
`LinkController` closes everything, waits, calls `AccessoryPort.reopen()` and starts a new `CarSession`, at most
`maxAttempts` times. `LinkState.isReconnecting` holds from the drop to the next picture; `Ended.attempts` says how many
were tried, with the original drop as the diagnosis. Call `detached()` only for a detach the platform reported: that
always ends the link.

**Lifecycle.** Implement `AccessoryPort` (permission + open) and drive `LinkController` from the USB broadcasts:

```kotlin
val link = LinkController(serviceScope, port, identity = { store.current() }, config = SessionConfig())
link.accessoryAttached(permitted = usbManager.hasPermission(accessory))   // ACTION_USB_ACCESSORY_ATTACHED
link.detached()                                                         // ACTION_USB_ACCESSORY_DETACHED
link.stop()                                                             // the Stop button
link.state.collect { render(it) }   // LinkState; Ended(diagnosis).diagnosis.sentence for the user
```

Or use one `CarSession(transport, identity, config)` directly: `start(scope)`, `stop()`, `detached()`, `result`.

**Video source.** On `CarEvent.VideoReady(format)` create the encoder at `format.frame` and draw the UI at
`format.uiSize` inside `format.picture` (`format.densityDpi`). On `KeyframeRequested` request a sync frame. Send each
output buffer:

```kotlin
session.offerVideo(bytes, isConfig = flags has CODEC_CONFIG, isKeyframe = flags has KEY_FRAME, timestampMicros = info.presentationTimeUs)
```

It suspends while the car's window is full and returns `Dropped(NO_FOCUS | AWAITING_KEYFRAME | NOT_READY)` instead
of queueing stale frames. Codec configuration never waits: it takes no place in the window and starts no
acknowledgement timer, because a car need not acknowledge it (an acknowledgement beyond the pictures outstanding is
taken for a configuration rather than counted stale). The session number in a video acknowledgement is not checked
(one stream per display); one that differs from the phone's is counted in `CarSession.videoAcksForOtherSession`.

**Input sink.** `CarEvent.Touch` carries `uiX/uiY` already mapped to UI pixels (`outside` = beyond the picture:
ignore it) plus the raw car units; `CarEvent.Key` carries a typed `CarKey` (BACK, HOME, VOICE, MEDIA, NAVIGATION).
A car without HOME (the 2023 Accord) reaches Home through the rail.

**Audio and microphone.** Call `startAudio()`, then `offerAudio(pcm, ts)`, then `stopAudio()`. The car is asked for
transient focus that lets it lower its own audio (3). If it answers with a state in which media may not play, it is
asked once more to pause its audio (2). `stopAudio()` gives the focus back. How a real unit answers a request to lower
its audio is unverified.

Call `openMicrophone()` only when the user asks, and `closeMicrophone()` when done. Audio arrives as
`CarEvent.MicrophoneAudio`. The session acknowledges each piece under the stream number the head unit named in its
answer (`MicrophoneResult.Opened.sessionId`; 0 when it named none). Stop, detach, failure or cancellation always close
the microphone, and a new session never reopens it by itself.

**Liveness.** `session.messagesReceived` is a `StateFlow<Long>` that counts every message received from the head unit on
any channel (set by the reader, so it moves while the engine is busy). The keepalive is the only guaranteed traffic:
with the default 10 s silence, an idle link can be quiet for 10 s. An app that must see the link alive within a second
sets `SessionConfig(timeouts = SessionTimeouts.withLivenessKeepalive())`. That pings after 0.5 s of silence, so a head
unit that answers pings is heard at least every 0.5 s plus its reply time; a ping is a few bytes. `:car` uses that by
default. A head unit that answers no pings is not dropped for silence, and this count cannot tell it from a dead one.

To follow the count across sessions without a collector per session, pass `onMessageReceived` to `CarSession`, or to
`LinkController`, which hands it to every session. The reader calls it with the new count for every message, and it
stops with the session. It must not block (use a `tryEmit` into a dropping buffer). A collector of `messagesReceived`
never ends by itself, because a `StateFlow` does not complete, so stop it when the session ends.

**Timeline.** `session.timeline` (or `link.timeline`) records the session marks. `FIRST_FRAME_SENT` and
`FIRST_FRAME_ACKNOWLEDGED` are about the first **picture** frame. `CODEC_CONFIG_ACKNOWLEDGED` is the car's first
acknowledgement of any video message after a codec configuration was sent. It equals `FIRST_FRAME_ACKNOWLEDGED` on a car
that never acknowledges configurations, as the earlier project's car did not.

The app adds `ENCODER_READY`, `FIRST_WORKING_TAP` and `FIRST_LIVE_APP`. Read the results with
`versionRequestToUsableHome()`, `cableToUsableHome()`, and `TimingSummary.of(values)` for median/p95 with failures
counted apart. The timeline holds only marks and milliseconds.
