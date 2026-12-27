<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Car link hardening after the security and safety reviews: JVM tests and emulator suite, 2026-12-19

**Emulator (API 37, userdebug), simulated head unit, not hardware.** The `:link`, `:headunit-sim` and `:car` changes
below are covered by JVM tests against the simulated head unit over an in-memory link. The full `:car` instrumented suite
was then run on one `userdebug` emulator image ([`device.txt`](device.txt)). Nothing here says anything about a real head
unit, USB, or a real accessory. AVD `car-test` was started read-only and not modified, and no physical device was
attached. Commands: [`commands.txt`](commands.txt).

## Counts

- **Full `:car` instrumented suite: 24 tests, 22 passed, 2 skipped by design.** The skips are
  `TimingRunTest.oneConfiguration`, which only runs in the timing run, and `ForeignDisplayAccessTest`, which only runs
  paired with `:windows`' `U_ForeignAppAccessTest`. See [`summary.txt`](summary.txt) and [`car-full.txt`](car-full.txt).
- **JVM: `:link` 81, `:headunit-sim` 73, `:car` 87 tests, 0 failed** ([`jvm-counts.txt`](jvm-counts.txt)).

## Item 1: an untrusted peer could grow memory before authentication (security M3). Confirmed and fixed

The review was right on both points:

- The inbox was `Channel(UNLIMITED)`, and the reader never suspended.
- An empty middle fragment never grew `Partial.size`, so neither byte cap tripped. Nothing capped the fragment count.

Fixes:

- **Inbox.** The head unit's messages go into a bounded channel (`QueueLimits.inboxMessages`, 64). When it is full,
  the reader stops reading. The app's commands keep their own channel.
- **Before auth-complete.** At most 64 messages and 256 KiB are accepted.
- **Fragments.** The reassembler refuses empty fragments, a fragmented first fragment that already holds the whole
  total, and out-of-order fragments. It caps the fragments it holds (2048) and the declared bytes (2 MiB).
- **Events.** The event backlog is capped at 1024; past that, events are dropped and counted, and `Ended` is always
  delivered.
- Every refusal ends the session with a typed `PROTOCOL_ERROR` (`WireError.LimitExceeded`, `Malformed`, `TooLarge`).

`HostileFrameTest` (7) checks the reassembler:

- 3000 random frame streams and 500 random byte streams. After every push, the bytes and fragments it holds stay
  within the caps, and every stream ends in messages or a `WireError`.
- 100 000 one-byte fragments stop at the fragment cap, and an empty fragment is refused at once.

`HostilePeerTest` (5) goes through a real session:

- 10 000 pre-auth pings end with `PROTOCOL_ERROR … messages before authentication`, with at most 64 read and 64 answered.
- 40 × 16 KB messages end with `bytes before authentication`.
- 100 000 empty fragments end with `empty fragment`.
- 150 random streams always end in a typed failure.
- An app that stops collecting events holds at most the cap while the session keeps running.

The car microphone's frame queue is also bounded now: 256 frames, oldest dropped.

## Item 2: head-unit sensor channel closed or refused was ignored (safety H2). Confirmed and fixed

New typed events: `CarEvent.SensorChannel(SensorChannelEvent)`, either `Started(type)` or
`Unavailable(type, reason, status)`. `SensorUnavailableReason` is one of `NOT_OFFERED`, `CHANNEL_REFUSED`,
`CHANNEL_UNANSWERED`, `CHANNEL_CLOSED`, `START_REJECTED`, `START_UNANSWERED` or `ERROR_REPORTED`. The deadline is
`SessionTimeouts.sensorStart` (3 s).

Car-data liveness is counted separately from link liveness. `CarSession.carDataReceived` (and the `onCarData`
callback) counts only sensor batches and sensor error reports that the head unit sends on its own.

`:car` exposes all of this next to `sensors`:

- `CarProjection.sensorChannelEvents` (a `SharedFlow`)
- `CarProjection.sensorStatus` (a `StateFlow` with the latest event per type for the current session)
- `CarProjection.carDataLiveness` (a `SharedFlow`)

`SensorChannelTest` (9, simulator) covers:

- all five sensors started;
- not offered, both per type and with no sensor service at all;
- the channel closed mid-session, giving `CHANNEL_CLOSED` for all five, after which batches are no longer car data;
- the channel refused, and the channel unanswered (after the 3 s deadline);
- a start rejected with status -1;
- the gear start unanswered: `START_UNANSWERED` after the deadline, and the next sensor is asked for;
- a sensor error;
- pings answered for 10 s, where `messagesReceived` rose by 10 or more while `carDataReceived` stayed 0, then 2 batches
  made it 2.

`CarDataLivenessTest` runs the same check through the host's link controller: link liveness at least 8 in 5 s,
car-data liveness empty. `LinkSignalsTest` adds 2 tests. `:vehicle` was not changed.

## Item 7: USB attach trampoline and passphrase (security L1, L4)

**L1: confirmed and fixed.**

- The exported attach activity now acts only on `USB_ACCESSORY_ATTACHED`, and only for an accessory that
  `UsbManager.accessoryList` lists and that passes the car filter. It hands on Android's own instance.
- The service never replaces the accessory of a live session; it only records `AttachIgnored(LINK_LIVE)`. So a forged
  intent cannot disturb detach detection.
- The USB step log keeps the newest 64 entries.
- `AttachCheckTest` (6) covers this.

**L4: partly wrong for `:car`.**

- `:car`'s API already takes a `CharArray` and wipes it: `IdentityDocuments.pkcs12(resolver, uri, CharArray)` and
  `IdentityVault.import`. There is no `String` overload in `:car`.
- The `String` is in `:app` (`CarScreenPage.kt`), which this change did not touch.
- Added: `IdentityVaultTest` now checks that a **rejected** PKCS#12 import also wipes the passphrase.
