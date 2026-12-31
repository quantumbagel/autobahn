<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# `:link` — the car link

Pure Kotlin/JVM (no Android imports, no JNI), depending only on kotlinx-coroutines. Run the tests with
`./gradlew --offline :link:test :headunit-sim:test`; the session tests are in `:headunit-sim`. See also [transport and the
conditions for JNI](../DECISIONS.md#transport), the [protocol sources](PROVENANCE.md) and [what has been
tested](../docs/TESTED.md).

The protocol tests run the production decoders on independent byte-level fixtures, so encoder and decoder can't agree by
construction. The fixtures (`src/test/resources/fixtures/headunit/*.hex`) are written from the documented field numbers by
`src/test/fixtures/make_headunit_fixtures.py`, which has its own encoder. Every value is synthetic.

**No test identity in this module's main code.** The generator `ThrowawayIdentity` (`@TestingOnly`) lives in `:headunit-sim`
(debug builds only). The user's own certificate comes from `secure/SelfMadeIdentity`: RSA-2048, X.509 v3, not a CA, valid ten
years, with the fixed subject `CN=Self-made phone certificate`. The subject is deliberately not a parameter. No production head
unit is known to accept one.

## Package map (`dev.quantumbagel.autobahn.link`)

| Package | Role |
| --- | --- |
| `wire` | Frame header and flags, fragmentation and reassembly with caps, minimal protobuf |
| `message` | Every message in the session, encode and decode; the car's make, model and year from discovery, never printed by `toString()` |
| `secure` | User identity import and validation; TLS 1.2 over `SSLEngine` inside protocol messages |
| `transport` | Byte paths: blocking streams (USB fd, TCP) and a controllable in-memory pair |
| `wireless` | Blocking phone-side WPP on caller-owned RFCOMM streams, before projection TCP |
| `session` | `CarSession`, the phone-side session engine |
| `state` | `LinkMachine` (pure reducer), diagnosis codes, `ReconnectPolicy`, `LinkController` |
| `timeline` | Startup marks, intervals, median and p95 |
| `geometry` | Picture inside the frame; car touch units → UI pixels |

## Wireless setup (WPP, before `CarSession`)

WPP and the projection session use different framing, message ids and versions. This package doesn't pair, join Wi-Fi, connect TCP
or start projection. It's written from public projects, not a specification, so a factory receiver may need something it doesn't do
([what is uncertain](PROVENANCE.md#phone-side-wireless-setup-wpp-2026-12-20)).

1. Give `WirelessSetup(input, output)` the connected Bluetooth streams for one attempt and call `negotiate()` once. It answers
   optional version requests (majors 1, 4, 5, 6), asks for network info and handles pings. It returns only after endpoint and network
   are valid.
2. Hand the **sole** reader to `servePings()` while joining and during projection. It returns on a clean end and throws on truncation,
   rejection or a fresh setup message. Never run two readers.
3. Once Wi-Fi is joined, call `connected()` once. Only then dial `address:port` as TCP client on the selected car network. On join
   failure call `failed()` instead. A partial write is terminal: discard the connection.
4. The caller owns timeouts, cancellation, closing, retry and handover. All calls can block.

`WirelessOffer` holds sensitive strings. It redacts `toString()`, but its properties aren't safe to log or keep.

Limits: 4 KiB per payload and 64 frames through negotiation. Only WPA2-Personal, an SSID of 1 to 32 bytes, a passphrase of 8 to 63
printable ASCII characters, a private IPv4 address and a port. No DNS or fallback security. A private address does **not** prove the
host is on-link or trusted: the caller must restrict routing to the selected network.

## Session sequence

| # | Phone (`CarSession`) | Head unit | Stage / mark |
| --- | --- | --- | --- |
| 1 | waits | `VersionRequest` (ch 0, clear) | `VERSION_REQUEST` |
| 2 | `VersionResponse` echoing the request for majors 1 to 4 (the bench sent 1.7, the earlier project's car 4.1); L04 for any other | starts TLS | `HANDSHAKE` |
| 3 | TLS 1.2 **server** in `EncapsulatedSsl`, presents the user's identity, accepts any head-unit certificate | TLS client | `SECURE_CHANNEL_UP` |
| 4 | — | `AuthComplete` (0 ok), in the clear or encrypted | `AUTH` |
| 5 | `ServiceDiscoveryRequest` (encrypted from here on) | `ServiceDiscoveryResponse`; the display is the first main (or untyped) sink with an H.264 Baseline format | `NEGOTIATION_DONE` |
| 6 | `ChannelOpenRequest` for display, input, media audio, microphone, sensors | `ChannelOpenResponse` each | `CHANNELS` |
| 7 | display `Setup(H.264)` → `Start(index)`; `KeyBindingRequest`; audio `Setup(PCM)`; sensors one at a time | `Config(window)`, `VideoFocusNotification`, `KeyBindingResponse` | `DISPLAY` |
| 8 | `CarEvent.VideoReady` + `KeyframeRequested`; the app sends `CodecConfig` and `Data` within the ack window | `Ack` per message, `InputReport`s, sensor batches | `DISPLAY_READY`, `INPUT_BOUND`, `FIRST_FRAME_*` |
| 8a | no video focus: no deadline, no picture, pings as in 9 | its own screen (reverse camera, radio) | `awaitingVideoFocus` |
| 9 | pings after 10 s of silence, or 0.5 s with `withLivenessKeepalive()`; `ByeByeRequest` on stop | answers, or says goodbye itself | ended |

**What doesn't end a session:**

- **A missing ping answer while anything else arrives.**
- **A gap in the acknowledgements.** After 5 s the outstanding pictures are forgotten and a keyframe is asked for. After 20 s without any
  acknowledgement the session ends as L10.
- **Late, duplicate or stale messages.** They're counted in `CarSession.ignored`.

At step 7, only usable H.264 configurations of the head unit are considered. Among identical dimensions the higher advertised frame rate
wins; a 30 fps receiver is never promoted to 60. `SessionConfig.correctionFor` is asked once for the per-car `PictureCorrection`, before the
format is chosen.

## Diagnosis codes

| Code | Name | Meaning (the sentence for the user is in `DiagnosisCode`) |
| --- | --- | --- |
| L01 | `ACCESSORY_NOT_OFFERED` | Android never handed over the accessory (or wouldn't open it) |
| L02 | `PERMISSION_DENIED` | The user denied USB permission |
| L03 | `NO_VERSION_REQUEST` | Accessory open, the car never started the protocol |
| L04 | `VERSION_MISMATCH` | The car asked for a major version outside `acceptedMajorVersions` (1 to 4) |
| L05 | `IDENTITY_REJECTED` | TLS alert or handshake failure, or auth complete with an error status |
| L06 | `NO_IDENTITY` | No usable identity configured |
| L07 | `TRANSPORT_FAILURE` | I/O error or stream cut inside a frame; carries the stage |
| L08 | `NEGOTIATION_STALLED` | The car stopped answering during TLS, auth, discovery or channel opens; carries the stage |
| L09 | `DISPLAY_NEVER_READY` | No display (the detail says what the service list lacks), refused display channel, or no display config |
| L10 | `FRAMES_NOT_ACKNOWLEDGED` | Pictures sent, nothing acknowledged for 20 s: blank-frame suspicion |
| L11 | `INPUT_NOT_WORKING` | **Hint only**: streaming but input never bound, or no touch yet in a car with a touchscreen |
| L12 | `HEAD_UNIT_SILENT` | A car that answered pings before sent nothing at all for 10 s after one |
| L13 | `HEAD_UNIT_ENDED` | The car said goodbye |
| L14 | `PROTOCOL_ERROR` | Malformed framing, an undecryptable record or an unreadable service list |
| L15 | `DETACHED` | Unplugged (detach always wins) |
| L16 | `STOPPED_BY_USER` | Stop pressed (or the session's scope was cancelled) |

A field whose wire type doesn't fit is skipped like an unknown one, so it reads as absent. A service without an id is left out and counted. The
head-unit info block (field 17) fills any identity part the top level leaves out, but its vehicle id is never read.

**For a connection history,** `CarSession.facts` (version, TLS offer, service list), `CarSession.trace` (ids, sizes and times of messages, never
contents) and `Diagnosis.cause` stay readable after the session ends. Without a certificate the session still answers the version request and records
what the car's first TLS message offers, then ends as L06.

## What an untrusted peer can make the session hold

Until auth-complete, the head unit (or anything posing as a USB accessory) is untrusted. Everything that stores its bytes has a limit:

| Where | Bound (defaults) | On overflow |
| --- | --- | --- |
| Frame decoder | one frame (≤ 65 543 bytes) plus one transport read | (can't overflow: two-byte length) |
| Reassembly (`FrameLimits`) | 1 MiB per message, 2 MiB declared across unfinished messages, 2048 fragments held; empty fragments, out-of-order ones and a first fragment that already holds the whole total are refused | `PROTOCOL_ERROR` |
| Messages read, not yet handled | 64 | the reader stops reading; nothing is dropped |
| Before auth-complete | 64 messages, 256 KiB | `PROTOCOL_ERROR` |
| Events waiting for the app's collector | 1024 | further events dropped and counted; `Ended` always delivered |

## Sensors and receipt times

The phone asks for driving status, speed, gear, parking brake and night mode, then for fuel, odometer and environment, one at a time and only for
those the head unit offers. The last three have uncertain layouts ([PROVENANCE.md](PROVENANCE.md)), so code that shows them must check that the value
is one a car could report.

Each sensor's outcome is `SensorChannelEvent.Started` or `Unavailable(type, reason, status)`. That separates "this car provides no gear" from "gear is
quiet". An unanswered start counts as unavailable after 3 s.

The reader stamps every message when it is whole, before any consumer sees it, and the time is carried through all events and the `ReceiptListener`.
`onCarDataAt` is told only of what the head unit sends on its own on the sensor channel, never of ping answers or acknowledgements. The default clock is
`System.nanoTime`; `:car` injects `SystemClock.elapsedRealtime()`.

## Plugging the app in

`:car`'s `CarProjectionHost` shows all of it. What to know:

- **Transport.** Closing the descriptor is what unblocks a read. Each `writeFrame` is one `write()` of one frame; EIO and ENODEV count as the car going
  away.
- **Identity.** `IdentityImporter().fromPkcs12(bytes, passphrase)` returns `Ok` or `Rejected(problem)`. Keep only the `ProjectionIdentity`, zero the
  inputs, and `destroy()` it on removal.
- **Lifecycle.** Implement `AccessoryPort` and drive `LinkController` with `accessoryAttached`, `detached` and `stop`. Call `detached()` only for a detach
  the platform reported: that always ends the link. After a drop of a connection that was up it reconnects by `ReconnectPolicy`.
- **Video.** On `VideoReady(format)` create the encoder at `format.frame` and draw the UI at `format.uiSize` inside `format.picture`. `offerVideo` suspends
  while the car's window is full and drops stale frames. Codec configuration never waits, because a car need not acknowledge it.
- **Input.** `CarEvent.Touch` carries `uiX/uiY` already mapped to UI pixels; ignore it if `outside`.
- **Audio.** The car is asked for transient focus that lets it lower its own audio. If media may not play in the state it answers with, it's asked once more
  to pause. How real units answer isn't known.
- **Microphone.** Call `openMicrophone()` only when the user asks. Stop, detach, failure or cancellation always close it, and a new session never reopens it.
- **Liveness.** The keepalive is the only guaranteed traffic. A head unit that answers no pings isn't dropped for silence. `onMessageReceived` must not block.
- **Timeline.** `FIRST_FRAME_*` are about the first **picture**. The timeline holds only marks and milliseconds.
