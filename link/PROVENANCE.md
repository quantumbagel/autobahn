<!-- SPDX-License-Identifier: GPL-3.0-or-later -->
# Provenance of `:link` and `:headunit-sim`

Both modules are Kotlin implementations written for Autobahn. We used protocol details (numeric IDs, field numbers,
enum values and message order) and observations from our earlier Rust project. No source code was copied
or translated from that project, AARE or anywhere else. The tables below trace each detail to its source.

Sources:

- **N-a** — notes on the earlier project's protocol code and simulator (not committed).
- **N-b** — notes on its Android car link (not committed).
- **R** — the earlier project's unpublished Rust sources, consulted **read-only** with `grep`/`sed` for single
  field-number and enum lines where the notes were silent.

## Facts taken from the notes (N-a §4, N-b)

| Area | Facts |
| --- | --- |
| Framing | 4-byte header (channel, flags, BE payload length), 8-byte header on FIRST-without-LAST (BE total plaintext length); flags FIRST 0x01, LAST 0x02, CONTROL 0x04, ENCRYPTED 0x08; payload = 2-byte BE id + body; chunking 16 120 / 16 124; 16 157-byte largest frame (TLS 1.2 GCM overhead 29); receive caps 1 MiB per message, 2 MiB unfinished; whole frames per write, messages never interleaved |
| Control ids | 0x0001–0x0013, 0x00FF and their bodies (version as raw BE u16s, status 0x0000/0xFFFF; auth status; discovery request fields 4/5; discovery response top-level fields; ping 1/3 and 1/2; bye-bye reason; voice session; audio focus request/notification values) |
| Service channels | channel 0 = control, others = service ids; channel open/close ids and fields; media ids 0x0000–0x800B and their bodies; input ids and the touch/key/relative report layout; touch actions; sensor ids, batch field tags, request order, gear and speed encodings |
| Sequence | head unit speaks first with its version (1.7 in the notes, which is the Mac bench's value: the car sent 4.1, see "Real-car behaviour" below); phone echoes the version with status 0; phone is the TLS 1.2 server, handshake records in clear `EncapsulatedSsl`, frames decrypted only when flagged; auth complete then discovery; channel opens in order display, input, media audio, microphone, sensors; setup → config → start, video only after focus 1 or 4; window = `max_unacked` (missing or 0 ⇒ 1), counted per message; key binding sent even when empty, retried once empty after a refusal; microphone opened with no setup (`08 01 20 01`); audio focus before audio start |
| Behaviour | the phone requests but does not judge the head unit's certificate; keepalive: ping after 10 s silence, give up after another 10 s only if a ping was answered before; goodbye wait 2 s; key list bound and the Accord's list without HOME; Accord touchscreen/frame shapes |
| Geometry | visible rectangle, margin split, `fit_centred`, touch mapping with one half-up rounding and clamping, SHOWN_AREA vs FULL_FRAME conventions, and the 1744×720-in-1920×1080 worked example and corner vectors |
| Instrumentation | the startup marks to record and how the earlier project's 5.34 s / 1.34 s figures were measured |

## Details checked against the Rust sources (R)

| Fact | Where (R) |
| --- | --- |
| Service sub-message field numbers: media sink 1/2/3/4/6/7, video config 1/2/3/4/5/9/10, audio config 1/2/3, media source 1/2, input source 1/2/5, touchscreen 1/2/3, sensor source 1 → sensor 1 | `proto/mod.rs` lines 167–253 |
| Enum values: codec types, audio stream types, display types, resolutions 1–9, frame rates, focus and bye-bye enums, pointer actions, touchscreen types, media config status, video focus modes | `proto/mod.rs` lines 539–720 |
| Sensor batch inner messages each carry their value in field 1 (speed int32, gear int32, brake bool, night bool, driving status int32); sensor request/response/error fields | `proto/sensors.rs` (field lines only) |
| `CodecConfig` body is the raw parameter sets with **no** timestamp; data bodies are an 8-byte BE microsecond timestamp + payload; the earlier project counted codec config against the ack window, and its `sink.rs` header says the Accord is thought to leave configurations unacknowledged (so it forgot outstanding messages on a stall). Autobahn does not count configurations at all (its own choice, from that behaviour) | `media.rs` 55–77, `sink.rs` 1–20, 210–219 |
| Auth complete with status −3 is the identity-rejected case | `session.rs` 930, 1444 |
| TLS role and policy wording (phone server, accept any head-unit certificate) | `tls.rs` 1–10 |

## Real-car behaviour (from the earlier project's evidence), 2026-12

A review of Autobahn against the earlier project's real-car evidence found that the phone side and the simulator shared
assumptions the car contradicted. We took only structure and behaviour from it, not captured values or code. Sources:

- **E-log**: the protocol event lines of the earlier project's real-car `daemon.log` files (2023 Accord drives), as quoted by the
  review. Only the counts and enums it quotes were used.
- **E-fix**: the structure of the earlier project's redacted service-discovery fixtures (the Accord, Google's desktop head unit,
  openauto), as decoded structurally by the review (field paths and wire types, no string contents), and the shape
  assertions of its test of the Accord list (`session.rs`, read-only).
- **R** as above: `session.rs` (version echo with status 0), `video.rs` (`VideoChannel::find`: codec on the sink or on
  each format), `sink.rs` (header: configurations thought unacknowledged; acknowledgement session id ignored),
  `microphone.rs` (session id from the response, default 0), `proto/mod.rs` (`HeadUnitInfo` field numbers,
  `AudioFocusState` 6 and 7, `MediaCodecType`, `DisplayType`), `media.rs` (0x800B on the Accord's media channel),
  `tools/transport/README.md` (AARE's head-unit table: zero fields left out, key held with no up, list in the clear).

| Fact | Source | Where it is used |
| --- | --- | --- |
| The car's version request was 4.1 in every recorded session; 1.7 was the Mac bench; an echo of 4.1 with status 0 was followed by a completed handshake | E-log (via the review), R `session.rs` | `SessionConfig.acceptedMajorVersions` (1..4: Autobahn's choice of range) and `newestVersion`; the real-shaped simulator sends 4.1 |
| A display may name its codec only on each video configuration (field 10), with no `available_type` (field 1) on the sink | E-fix (Accord, desktop head unit), R `video.rs` | `MediaSinkService.codecOf`, `h264FormatIndices`, `isMainDisplay`; fixture `real-shaped-service-discovery.hex` |
| The shape of a real list: several formats largest first, display id and type on the sink, packed key codes, unused services (Bluetooth, vendor extensions, a guidance sink), top-level field 16, the head-unit info block 17 (with a vehicle id at 17/4) | E-fix | the fixture and `HeadUnitProfile.realShaped()`; every value synthetic, service ids chosen not to be the car's |
| The Bluetooth service of a list (field 6) begins with the car's own address (its field 1) | E-fix | `ServiceDiscoveryResponse.bluetoothAddress`, one of the things a car is known again by. Autobahn hasn't read one from a car; one that isn't an address counts as none |
| `HeadUnitInfo` fields 1, 2, 3, 5, 6, 7, 8 (4 is a vehicle id) | R `proto/mod.rs` | `ServiceDiscoveryResponse.headUnitInfo` |
| The car never acknowledged codec configurations (9 acknowledgements for 1 configuration and 9 frames) | E-log (via the review), R `sink.rs` | configurations kept out of the window and timer; `HeadUnitBehavior.ackCodecConfig` |
| Acknowledgement session numbers are not checked by the earlier project, and the car's acknowledgements counted there | R `sink.rs` | `CarSession.videoAcksForOtherSession`; the real-shaped simulator acknowledges with 0 (the car's own number is **not known**) |
| The microphone stream's number comes from the head unit's answer, default 0 | R `microphone.rs` | `MicrophoneResult.Opened.sessionId`; the real-shaped simulator names 5 (synthetic) |
| The car took focus away and gave it back during drives; the earlier project had no deadline for the first focus | E-log (via the review), R `video.rs` | `CarSession.awaitingVideoFocus`; `HeadUnitBehavior.focusDelayMillis` (1.5 s: synthetic) |
| The car's Talk key (SEARCH) came as a press with no release, six times in one drive (earlier drives sent both) | E-log (via the review), AARE row d | `HeadUnitBehavior.keysWithoutRelease`, `keyDownOnly`; fixture `key-press-only.hex` |
| Audio focus 6 is media only, 7 guidance only | R `proto/mod.rs` | `AudioFocusNotification.isGain` |
| An audio underflow notice (0x800B) on the media channel | R `media.rs` | the real-shaped simulator's unasked messages |
| The car's video and audio windows were larger than the bench's and different from each other | E-log (via the review) | the real-shaped simulator uses 12 and 20 (synthetic values, not the car's) |

**Unknown, and chosen to test the phone's harder path in the real-shaped simulator:** whether auth complete arrives
encrypted (aasdk-based units send it in the clear; the simulator sends it encrypted), which session number the car's
video acknowledgements carry, whether its microphone answer names one.

Don't commit real captures, even redacted ones. The fixtures in
`src/test/resources/fixtures/headunit/` are synthetic, and each has a `.license` sidecar saying so.

## Autobahn's own choices (not from any source)

Diagnosis codes and sentences; stage timeouts (10 s), ack timeout (5 s), lost-touch hint (20 s), write-failure grace
(250 ms); reconnect policy; the `LinkController`; `ThrowawayIdentity` (in `:headunit-sim`), `SelfMadeIdentity` and the
DER encoder they share (written from X.690 and RFC 5280); the simulator's design, fault set and TCP runner; the
SEI-carried state used by tests.

## Uncertain — only a real head unit can settle these

1. Navigation focus field layout (`type` in field 1, 1 native / 2 projected): from general knowledge of the public
   aasdk definitions; not confirmed in the notes or R (the earlier project does not handle nav focus).
   f1xpl/aasdk has no names for the values, but f1xpl/openauto answers every request of the phone with 2, so 2 is the phone's navigation (seen 2026-12-30; until then we had them the other way round). Nothing in the app asks for it yet.
2. Whether Android's TLS stack (Conscrypt) accepts the X.509 v1 identities cars expect as a TLS 1.2 server
   certificate, and which cipher suites real head units offer.
3. Touch convention (shown area vs full frame) and touch/key timestamp units per car.
4. Whether a car expects `MediaStop`/`MediaStart` (or a new session id) around video focus changes; Autobahn keeps
   session id 1 and only stops/starts sending.
5. Whether `AuthComplete` arrives encrypted or clear on real cars (both are accepted; the reader can decrypt before the
   phone's last handshake flight is written, so an encrypted one sent at once is not refused).
   What a car does that asks for more than 4.x and gets 4.1 with status 0 isn't known either. The answer carries a version of
   its own next to the status, so we take it as the place to name ours. That a receiver called Open Headunit asks for 6.1
   is from a report, and we haven't seen it.
6. Whether focus can arrive before `Start`, multiple configs, odd margins (`CEIL_FIRST`), and real ack timing; how
   long a car may withhold video focus (the phone waits without a deadline).
7. Every service-list shape beyond the synthetic presets.
8. The fuel, odometer and environment readings (sensor types 6, 5 and 11, added 2026-12-24). N-a records the type
   numbers and that fuel carries a level (percent, marked uncertain there), a range in the car's own unit and a low-fuel
   warning, but no field numbers, and nothing about the other two. The rest is from general knowledge of the public
   aasdk definitions and not confirmed by any source above: fuel level 1, range 2, low-fuel warning 3; odometer total
   1 and trip 2 in km × 10; environment temperature 1 in °C × 1000. So `:link` reads every field as optional and drops a
   message it cannot read without the rest of its batch, and `:app` (`CarSignals`) shows a value only when a real car
   could report it (0 to 100 %, more than 0 and at most two million km, a trip no longer than the odometer, -60 to 60 °C
   and nothing so close to zero that it looks like another scale). The range is read and never shown: its unit is
   unknown. A wrong scale that still gives a plausible number cannot be noticed without a car.

## Licenses of the sources

Read 2026-12-30 in each project's own repository, at the commit that was used. We took numbers and the order of messages, no code. If code had been copied:

| Source | What its repository says | With GPL-3.0-or-later |
| --- | --- | --- |
| [f1xpl/aasdk](https://github.com/f1xpl/aasdk/tree/9ee5283245a630afce3a441696b9dde484ecbcd9) `9ee5283` | GNU GPLv3 in the README. Each of the 96 files in `aasdk_proto/` says version 3 "or (at your option) any later version". Copyright (C) 2018 f1x.studio (Michal Szwaj) | Compatible |
| [opencardev/openauto](https://github.com/opencardev/openauto/blob/4cc739b813622739b09352655581072fc4d39280/LICENSE) `4cc739b` | GPLv3 in LICENSE, "or any later version" in its files | Compatible |
| [opencardev/aasdk](https://github.com/opencardev/aasdk/tree/5483c6481742d35bd9ed5923eb74a3562eeab84b) `5483c64`, `9bf6adf` | GNU GPLv3 in the README, which links to a LICENSE file that isn't there. The C++ files say version 3 or later. **None of the 254 files under `protobuf/` names a license or an owner** | C++: compatible. `protobuf/`: [open](#open-items) |
| [gartnera/headunit](https://github.com/gartnera/headunit/tree/1cfb398d5b81bbc586dd11f111aa40bc0a1edb88) `1cfb398` | AGPL-3.0, and "or any later version" in the notice of Michael A. Reid | **Not for copying.** AGPL code may be combined with GPLv3 code, but stays under the AGPL. The earlier project used it to compare numbers. We found none of ours that only it has |
| Enum tables of Google's Desktop Head Unit | Part of the Android SDK. [Its terms](https://developer.android.com/studio/terms) (3.4) forbid copying, reverse engineering and derivative works | **Not compatible**, and naming Google doesn't change that: [open](#open-items) |

The sources of the wireless setup are [below](#phone-side-wireless-setup-wpp-2026-12-20), with their licenses. MIT and GPLv3 fit. AARE and open-android-auto have version 3 in LICENSE;
don't copy from them without checking that a file may also be used under later versions.

## Open items

- **Numbers that come from Google's own tables.** [The commit](https://github.com/opencardev/aasdk/commit/e8236a67) that brought `protobuf/` to OpenCarDev's aasdk says it follows
  [galdocs](https://milek7.pl/.stuff/galdocs/readme.md), and galdocs says its definitions were extracted from the Desktop Head Unit's binary. So the README's GPLv3 can't be relied on for
  them, and AARE's copy has the same origin. The earlier project also read enum tables of the Desktop Head Unit itself.

  Most of our ids, fields and values are in f1xpl/aasdk of 2018 too, or are Android's own constants (key codes, touch actions). These aren't:

  | What | Used for | Another source |
  | --- | --- | --- |
  | Frame rate 1 = 60, 2 = 30 | Choosing the video format | **None.** f1xpl/aasdk and gartnera/headunit have it the other way round |
  | Resolutions 4 to 9 | Formats above 1080p, and upright ones | None |
  | Codec on each format (10), display id and type on a display (6, 7), display id on the input (5), head-unit info (17), service list field 14, touchscreen type (3) | Finding the main display and naming the car | 10, 6, 7 and 17 were seen in the Accord's list; what they mean wasn't |
  | Video focus 3 and 4, ids 0x0009, 0x00FF, 0x800B and 0x8004 with its fields, ping data | Reading messages that are then ignored, logged or end a channel | 0x800B was seen from the Accord |
  | Audio stream 4, voice session 1 and 2, negative status codes, driver position | Names and one default | Voice session: gartnera/headunit |
  | Key codes 65537, 65538, 65540 | Buttons for media, navigation and phone | Seen in the Accord's list. Their names weren't |
  | The scales of odometer and temperature, the meaning of the microphone's answer, "unsolicited" in audio focus (2), density field 9 | Reading and showing values | None |
  | Wireless setup: fields of the version messages and of the start response, status codes, ids 8 to 10 | Wireless setup | None that is independent. They are in OpenCarDev's and AARE's tables, not in galdocs, and nobody says where they are from. Ids 1 to 7 and the network fields are in WirelessAndroidAutoDongle (MIT) |

  Whether bare numbers needed to talk to a car may be used although their source may not be copied is a legal question. **The owner decided on 2026-12-31 that they ship, wireless setup included,** knowing this list and
  that no lawyer has looked at it. The smallest way out, should that change: leave out what is only read and ignored, leave wireless setup out of the release or keep to what the MIT project has, and take the rest from the service list and the messages of a real car, beginning with the frame rate.

## Where the driver sits (service discovery field 6), 2026-12-24

Neither the notes nor the evidence of the earlier project mention field 6. Autobahn reads it as the driver's position: 0
left, 1 right, 2 middle, 3 unknown. The public schema of opencardev/aasdk (`main`, read 2026-12-24) numbers it the same
way (`DriverPosition`); no car data backs it up. Only 1 has an effect: the rail starts on the right until the user moves
it.

Older receivers built on earlier public schemas call the same field "left-hand-drive vehicle" (a flag) and would send 1
for a driver on the **left**. The rail is then on the wrong side until it is moved once in Overview. The connection
report prints the number as it came (`Driver position:`).

## Phone-side wireless setup (WPP), 2026-12-20

Written from public projects and reports of how receivers behave, not from an official specification or our own car. No
code, schemas or test vectors were copied, and the tests use synthetic streams.

| Source (pinned where possible) | Facts used | License |
| --- | --- | --- |
| [OpenCarDev aasdk wireless tables](https://github.com/opencardev/aasdk/tree/9bf6adf933665dee26532201719fac14a047ccf1/protobuf/aap_protobuf/aaw) | IDs 1–7, start endpoint fields 1/2, network fields 1–4, empty info request, status fields and codes (0, −1, −11), older empty version request | [README](https://github.com/opencardev/aasdk/blob/9bf6adf933665dee26532201719fac14a047ccf1/Readme.md) says GPLv3, but there's no LICENSE file at this revision |
| [WirelessAndroidAutoDongle wireless definitions](https://github.com/nisargjhaveri/WirelessAndroidAutoDongle/tree/ef645221ec28e87361391b9bdcf27e31ff48cb6f/aa_wireless_dongle/package/aawg/src/proto) and [Bluetooth exchange](https://github.com/nisargjhaveri/WirelessAndroidAutoDongle/blob/ef645221ec28e87361391b9bdcf27e31ff48cb6f/aa_wireless_dongle/package/aawg/src/bluetoothProfiles.cpp) | Mode 8 is WPP WPA2-Personal, not the in-session enum; start without version, info request/response | [MIT](https://github.com/nisargjhaveri/WirelessAndroidAutoDongle/blob/ef645221ec28e87361391b9bdcf27e31ff48cb6f/LICENSE) |
| [OpenAuto Bluetooth server](https://github.com/opencardev/openauto/blob/4cc739b813622739b09352655581072fc4d39280/src/btservice/AndroidBluetoothServer.cpp#L40-L85) and [open-android-auto setup notes](https://github.com/mrmees/open-android-auto/blob/61eab61c5f9968154ff1a80faa8c0a427b208479/docs/wireless-bluetooth-setup.md#L156-L168) | Receiver listens, version and start can arrive together; two big-endian u16s (payload byte count then id) before protobuf; phone dials TCP. Notes describe a different early start response order. | [OpenAuto GPLv3](https://github.com/opencardev/openauto/blob/4cc739b813622739b09352655581072fc4d39280/LICENSE), [open-android-auto GPLv3](https://github.com/mrmees/open-android-auto/blob/61eab61c5f9968154ff1a80faa8c0a427b208479/LICENSE) |
| [AARE expanded tables](https://github.com/prototux/AARE/tree/641432555605df0f00dc1f5af25329965b5cd5dc/aap/src/main/proto/aap_protobuf/aaw), [behavior notes](https://github.com/prototux/AARE/blob/641432555605df0f00dc1f5af25329965b5cd5dc/aap/src/main/kotlin/net/prototux/aare/aap/wireless/WirelessBootstrap.kt#L92-L109), [version discussion](https://github.com/prototux/AARE/pull/232), [ordering](https://github.com/prototux/AARE/pull/252), [restart report](https://github.com/prototux/AARE/pull/395) | Version tags 1/2, channel type 3 → 5, status 4; older 1.0 default; reported compatible major families; ping 8/9 timestamp 1, rejection 10; unsolicited info, factory-oriented post-join 7 then 6, setup restart risk | [GPLv3](https://github.com/prototux/AARE/blob/641432555605df0f00dc1f5af25329965b5cd5dc/LICENSE); see also [schema attribution](https://github.com/prototux/AARE/blob/641432555605df0f00dc1f5af25329965b5cd5dc/aap/src/main/proto/NOTICE.md) |

The [wireless bootstrap choices](../DECISIONS.md#projection) are Autobahn's own. See the [README](README.md) for the
bounded field view, duplicate and truncation checks, frame limits and redaction.

On 1 January 2027 we tried answers on our own 2026 Honda Accord, which asks for version 4.1. It hung up within 0.2
seconds unless the version answer had a serial (field 3), and a device ID (field 6, then 1) alone didn't help. It never
started by itself. After an empty start request from the phone it answered −6 (not yet), 0 with its address, or −4
(already started), and it offered security mode 40 (WPA2 and WPA3 together). We sent the device ID and a ping every
second too, and haven't tried without them. What these fields and codes mean comes from
[AARE's tables](https://github.com/prototux/AARE/tree/641432555605df0f00dc1f5af25329965b5cd5dc/aap/src/main/proto/aap_protobuf/aaw)
and [notes](https://github.com/prototux/AARE/blob/641432555605df0f00dc1f5af25329965b5cd5dc/docs/research/gearhead-notes.md#32-wireless-bluetooth-rfcomm--wi-fi)
(GPLv3), which cite Google's app. No code was copied.

**Uncertain:** that's one car. Autobahn has no alternative adapter order, setup extensions or network fallback; a
receiver requiring any of these may not proceed.

## What plays, turns and calls (services 9, 8 and 10), 2027-01-01

Ids, fields and values are from the tables and notes of AARE that are linked [above](#phone-side-wireless-setup-wpp-2026-12-20).
No code was copied. They say that a car on protocol 1.6 or later reads the newer messages for turns (0x8006, 0x8007), an
older one only 0x8004 and 0x8005, and that it gets one kind and never both.

Our 2026 Honda Accord offers services 8 and 9 and not 10. It asks for a second between two turns and for turns of type 2,
which we read as arrows that the car draws itself. Covers showed behind its wheel on 1 January 2027. Its Android Auto logo
flashes at each new cover, much less with 64 pixels than with 128 or 256.

A real route in Google Maps showed the right direction there, without the distance. We had sent "0.2" with unit 4, whole miles.
Tenths have units of their own, 3 and 5, and we send those now.

**Uncertain:** whether the distance shows with them. The tables number the player's state 1 stopped, 2 playing, 3 paused. The
notes on Google's app say 1 playing, 2 paused, 3 stopped. We send the former.

## Sound of the phone's apps, 2027-01-01

Seen on our 2026 Honda Accord, by cable: its sound window was 24 messages. With 960 frames in a message, the same stream
number each time and no end to waiting for an answer, it played about half a second and then nothing. With 2,048 frames, a
new number for each start and a wait of 200 ms at most, it confirmed 97 of the first 100 and went on. We changed these
together and don't know which one mattered.
