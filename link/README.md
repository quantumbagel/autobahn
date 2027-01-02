<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:link`: talking to the car

Link speaks the protocol between the phone and a car's head unit: framing, encryption, messages, and the order they
come in. It's plain Kotlin and knows nothing of Android, USB or video encoders. Those are in
[`:car`](../car/README.md).

There's no official specification to work from. [PROVENANCE.md](PROVENANCE.md) says where every number comes from and
what we're still unsure about. Read it before you change a field, and add to it when you learn something.

## Start here

In [the main package](src/main/kotlin/dev/quantumbagel/autobahn/link/):

- `session/CarSession.kt` runs one connection from the first byte to the goodbye.
- `state/LinkController.kt` sits above it: plug in, detach, stop, reconnect. `LinkMachine.kt` has its rules as a pure
  function.
- `message/` has every message, `wire/` the frames and a small protobuf reader.
- `secure/` checks the user's certificate and handles TLS. Pass an empty character array to
  `IdentityImporter.fromPkcs12` for a file without a password.
- `wireless/WirelessSetup.kt` is the talk over Bluetooth before a wireless session.

`CarProjectionHost` in `:car` uses all of it.

## How a session goes

1. The car speaks first and asks for a protocol version. We echo it if the major version is 1 to 4. A car
   that asks for something newer gets 4.1, the newest we know, and decides whether that will do.
2. TLS 1.2 follows, with the phone as the **server**. The phone shows the user's certificate, and accepts any from the
   car.
3. The car says that it's satisfied, and we ask for its list of services.
4. We open display, input, audio, microphone and sensors, as far as the car has them, and set up the picture.
5. `VideoReady` tells `:car` to start its encoder. From then on pictures go out, and touches, keys and sensor readings
   come in. The car confirms pictures, and says how many may be on their way.
6. In quiet moments we ping. Either side can say goodbye.

A message that has been encrypted is always written to its end, even if whoever sent it is cancelled. The car can't read
anything after a missing piece. Closing the link still ends a blocked write.

A car may keep its own screen in front, for example for the reverse camera. The session then waits, however long it
takes.

Wireless starts with a separate exchange over Bluetooth, in which the car names its Wi-Fi and address. Call
`WirelessSetup.negotiate()` once. After that exactly one reader stays in `servePings()`, and you call `connected()`
when the phone has joined the network. Run `keepAlive()` beside them the whole time. Newer cars hang up on a phone that
doesn't say who it is or goes quiet, and some wait until the phone asks them to start. It takes frames of up to 4 KiB, refuses duplicate or cut-off fields, and hides
the Wi-Fi password in `toString()`. Don't log the properties themselves.

## Diagnosis codes

When a connection fails, the app shows a sentence and a code. They're in `DiagnosisCode`.

| Code | What happened |
| --- | --- |
| L01 | Android never gave us the car, or wouldn't open it |
| L02 | The user said no to USB access |
| L03 | The connection opened, but the car never started talking |
| L04 | The car's first message names no version we could answer |
| L05 | The car refused the certificate |
| L06 | There's no usable certificate |
| L07 | Reading or writing failed |
| L08 | The car stopped answering while we were setting up |
| L09 | There was no display we can use |
| L10 | We sent pictures and the car confirmed none for 20 seconds |
| L11 | Only a hint: the picture runs, but no touch has come yet, or the car closed its input |
| L12 | The car answered pings before, and then went silent |
| L13 | The car said goodbye |
| L14 | The car sent something we can't read |
| L15 | The cable came out |
| L16 | The user stopped it |

A car that hangs up without a goodbye also ends as L15. Then the diagnosis has the cause `STREAM_ENDED`, which a cable that
Android reported as gone doesn't have. Pulling the cable can look the same, so don't claim to know.

For a refusal, `Cause` has the car's own TLS alert, such as `CERTIFICATE_EXPIRED`. We read it from the bytes, because Java and
Android's TLS library word it differently.

After the end you can still read `CarSession.facts` and `CarSession.trace`. The trace has ids, sizes and times of
messages, never their contents.

## What an untrusted peer can make the session hold

Anything can pretend to be a car. So whatever stores bytes from the other side has a limit: 1 MiB for a message, 2 MiB
for all unfinished ones, and 64 messages or 256 KiB before the car is through with the handshake. Going over ends the
session with L14. Two things don't end it. When 64 messages wait to be handled, we stop reading until there's room.
When 1,024 events wait for the app, further ones are dropped and counted, except the one that says it's over.

If you add something that keeps data from the car, give it a limit too. `HostileFrameTest` here and `HostilePeerTest`
in `:headunit-sim` try to break them.

## Test it

```sh
./gradlew :link:test :headunit-sim:test
```

Whole sessions are tested in [`:headunit-sim`](../headunit-sim/README.md), against a simulated car. The tests here
read bytes written by [a separate Python script](src/test/fixtures/make_headunit_fixtures.py) with an encoder of its
own. That's on purpose: if our encoder and decoder share a mistake, testing one with the other won't show it. Never
commit a recording of a real car.

## Things that cost us time

- Codec configurations never wait for a confirmation, because one real car never confirms them.
- Cars send readings when they change, so silence can be fine. `SensorChannelEvent` tells a sensor the car doesn't
  have from one that's just quiet.
- Each message gets its time when its last byte arrives, before anyone handles it. Pass that time on. If you take the
  time later, old data looks fresh.
- We aren't sure about the scales of fuel, odometer and temperature. Check that a value is one a car could report
  before you show it.
- Only closing the descriptor wakes a blocked read.
- Call `detached()` only when Android said the car was unplugged. It always ends the link, without a reconnect.
- Losing one confirmation or one ping isn't the end. After five seconds without confirmations we forget the pictures
  on their way and ask for a new keyframe.
