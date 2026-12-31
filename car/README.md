<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:car` — projecting Autobahn onto a car screen

Ordinary app code for stock Android 10+: no ADB, root, helper process or hidden APIs. (Autobahn as a whole needs App windows and
Android 12+.) It depends on `:link`, coroutines, AndroidX and Compose UI, and never on `:app`, `:core`, `:vehicle` or
`:assistant`. [What has been tested](../docs/TESTED.md) is tracked in one place.

A production head unit needs a projection certificate and key that it accepts, and Autobahn doesn't include one. The app can
make a self-signed certificate, but no production car is known to accept those.

Run the JVM tests with `./gradlew --offline :car:testDebugUnitTest`. The [device tests](#simulated-head-units) run against
`:headunit-sim`. The emulator has no USB accessory support.

## Package map

In the [main package](src/main/kotlin/dev/quantumbagel/autobahn/car/):

| Package | Owns |
| --- | --- |
| `identity` | Vault: import, validation (`:link` `IdentityImporter`), AES-GCM with a Keystore key, replace, expiry, remove |
| `usb` | Accessory filter and no-UI attach activity, permission, `openAccessory` → `StreamTransport`, step log → distinct explanations |
| `wireless` | Paired Bluetooth selection, RFCOMM, local Wi-Fi request and network-bound TCP socket ([UUID source](PROVENANCE.md)) |
| `output` | Encoder planner and probe, load reduction, `MediaCodec` H.264, the video pump, private `VirtualDisplay`, `Presentation`, redraw policy |
| `input` | Car touches → `MotionEvent`s dispatched into **our own** views (no injection), keys → Back dispatcher, `onHome`, `onTalk` |
| `audio` | Reply PCM to the car's media sink; the car microphone as a `Flow` |
| `history` | The last 20 attempts on disk, and what the report says about them |
| `service` | `CarProjectionHost` (one link, per-session parts, ordered teardown), `CarProjectionService` (foreground service and Stop) |
| `src/debug/.../bench` | In-process bench: simulator + real session, output and input. Not in release builds |

`:app` calls `CarProjection.install(CarProjectionConfig(...))` in `Application.onCreate`, so that it is in place again after process
death. `CarProjection` has the state, sensors, reply audio and microphone.

## Startup sequence and timeline marks

**USB.** Cable → `AccessoryAttachActivity` (finishes at once) → `CarProjectionService` → `LinkController`: `ATTACH` → permission →
identity from the vault → `openAccessory` (`USB_HANDOFF`) → `CarSession`: `VERSION_REQUEST`, `SECURE_CHANNEL_UP`, `NEGOTIATION_DONE`,
`INPUT_BOUND`, `DISPLAY_READY` → on `VideoReady` the encoder, display and presentation are built → `ENCODER_READY` →
`FIRST_FRAME_SENT` / `CODEC_CONFIG_ACKNOWLEDGED` / `FIRST_FRAME_ACKNOWLEDGED` → `FIRST_WORKING_TAP`.

`CODEC_CONFIG_ACKNOWLEDGED` is the car's first acknowledgement of any video message (an acknowledgement carries no message identity). A
car that never acknowledges configurations gives both marks at once, as the earlier project's car did.

**Wireless.** Selecting a paired car opens Bluetooth RFCOMM, uses `:link`'s WPP exchange to get the car's WPA2-Personal network and
private IPv4 endpoint, then requests local-only Wi-Fi. Only the TCP socket uses that network. From `WIRELESS_HANDOFF` on it's the same
`CarSession`. Setup has 90 seconds, including approval, and the TCP dial 8. After the phone has joined the Wi-Fi, losing Bluetooth ends
nothing. Wireless never starts automatically or while the phone is locked. [How to try
it](../docs/DEVICE_CHECKS.md#car-over-wireless).

Only one session runs at a time. Plugging in a cable doesn't interrupt wireless; the phone offers **Switch to USB**. `KnownCars` keeps
the newest eight cars that have shown a picture over wireless, for "Connect to …".

### Pictures

Frames reach the encoder only when the UI draws: on each change, 120 ms after a burst, about once a second when idle, and with a keyframe
at least every 2 s. The display is the frame (such as 1920 × 1080), the UI sits at the picture (1744 × 720 at +88+180), and the margins are
black.

- **Encoder choice.** The car offers H.264 Baseline only, so every configuration tried names a Baseline profile. Encoders are ranked for the
  exact frame: size, usable VBR or CBR, hardware before software, and the rate. The fallback drops the level, then 60 to 30 fps, never the
  profile. Before anything is sent, the codec configuration must hold an SPS and a PPS with profile_idc 66 at the car's frame size.
  Otherwise the session ends with "This phone couldn't make the picture".
- **Pacing.** 60 fps if the receiver offers it and the encoder supports it at that size, else 30. `FramePacer` spaces early pictures before the
  session takes the writer lock. `LimitedFrameClock` thins the phone's frames to the encoder's rate, so a 120 Hz phone doesn't compose the car
  screen twice for every picture.
- **Heat and memory** (`LoadGovernor`), one step at a time: light heat asks hosted apps for 30 fps (a vote Android may ignore), moderate makes a
  new encoder at 30 fps and 60 % of the bitrate, severe closes the apps kept out of sight. Each step back up takes three minutes of a cooler phone.
  Low memory closes the kept apps at once.
- **Bitrate follows the car** (`BitrateControl`): two confirmations slower than 300 ms, or one slower than a second, cut it by 40 %. Ten seconds
  below 150 ms give a tenth back. These limits are guesses, not taken from a car.

## When the encoder, the screen or a handler fails

A failure must never leave a frozen picture on a session that looks healthy.

- **Encoder** (`VideoPump`): replaced once if it throws, ends its stream, or produces nothing for 5 s while the screen kept drawing. If the new one
  fails within 30 s, the session ends ("The picture stopped").
- **Our screen** (`CarScreen`): an exception in a composable stops Compose's recomposer, so the UI is composed again from scratch, once. A second
  failure within 30 s ends the session.
- **One event** (`EventGuard`): an exception while handling a touch, key or other car event loses that event, never the process. In an event the
  picture depends on, it ends the session with a reason.

## Connection history

`AttemptRecorder` writes one `ConnectionRecord` per attempt to `noBackupFilesDir/car-history/attempts.bin` (newest 20). It holds numbers, fixed words
and the codec's name, and beside that what the car calls itself and its head unit. `ConnectionReport` has a line for each car, a line for each attempt, and everything about the last one that failed. It is
written line by line, so a new field isn't shared until someone adds a line for it. Words in a car's names that could be a VIN, an address or a number are left out. The bench and tests record nothing.

## Waiting for the car's screen (video focus)

A car may start on its own screen (reverse camera, radio) and switch to the phone later, or take its screen back mid-session. `:link` then keeps the
session alive with no deadline, and the phase is `WAITING_FOR_CAR_SCREEN` ([policy](../DECISIONS.md#projection)).

- **Before the first picture, nothing is built,** so it costs no encoder power, but output startup waits until the car switches.
- **Focus taken away:** the display stops drawing into the encoder, an open gesture is cancelled and touches are ignored. Keys still reach the app, so
  Talk works by voice.
- **Focus back:** the codec configuration goes out first, then a sync frame.

`ProjectionState.surface` (`SurfaceLifecycle`) says where the car picture is: `STARTING`, `SHOWING`, `RELEASING`, `RELEASED`, each once per session.
`RELEASED` comes when the session has ended and its presentation, display and encoder are released.

## Lifetime

| Situation | What happens |
| --- | --- |
| Phone locked | The attach activity runs over the lock screen; the private display keeps drawing unless the phone pauses app displays with its own screen ([limits](#cannot-be-done-as-an-ordinary-app)) |
| Screen off | Partial wake lock while a session runs (`WakeHold`); frames and taps continue, with the same exception |
| Swiped from recents | The foreground service keeps projecting. A manufacturer's task killer may still end it |
| Process death | `START_NOT_STICKY`: nothing restarts, and the microphone is never reopened. The next attach starts a fresh session |
| Reboot | No boot receiver. Before the first unlock the app can't run |
| Stop, detach, failure | Teardown in order: startup, input (CANCEL), microphone, reply, video pump, presentation, display, encoder, wake lock, identity |

**The accessory's bytes.** `FileInputStream` on Android turns a zero-byte read into end of stream, so `AccessoryStreams` uses `Os.read`/`Os.write`; a
zero-length USB packet is retried, not taken for a detach. The descriptor is closed only through the `ParcelFileDescriptor`, and that close is what wakes
a blocked read.

**Re-opening without a replug is refused.** Once a session in this process has opened a handle, it isn't opened again until Android reports the car
attached or detached, because the accessory driver may hand a new session the old one's unread bytes. "Connect via USB" then explains "Plug in again".

**Starting the service.** Both `startForegroundService` and `startForeground` are guarded, and a refusal becomes a typed `ForegroundOutcome.Refused` with
an explanation. The type is `connectedDevice`. While the user allows location, it adds `location` in a second step (`ForegroundStart.locate`), because
Android lets an app that isn't on screen see where the phone is only through such a service. If Android refuses, the session goes on without it. This
module never reads a position.

**Reconnecting after a drop.** When a working connection drops, `:car` makes at most three full attempts, 1, 3 and 6 s apart. A connection that holds for a
minute gets its three attempts back. There is none after Stop, a detach, the car's goodbye or a refused certificate, or for a first connection that never
came up. The microphone stays closed.

**Attaching.** Each USB cable event starts one session, at most 5 automatic starts per minute (`AttachThrottle`). The attach activity must be exported
because Android starts it, so any app can start it with any extras. It acts only on `USB_ACCESSORY_ATTACHED` for an accessory that
`UsbManager.accessoryList` lists and that passes the car filter, and passes on Android's own instance (`AttachCheck`). It never replaces the accessory of a
live session.

**USB permission.** Without it, Android's prompt shows on the **phone's** screen. The wait ends with an answer, a detach, after a minute, or on Stop. The
`PendingIntent` is explicit and mutable, because `UsbManager` must add the answer to it. The identity lookup and the open together get 15 s; whatever a blocked
Android call returns after that is discarded.

`POST_NOTIFICATIONS` is optional. Without it Android hides the projection notification, and projection still runs.

## Input

**Keys (`KeyRouter`).** Back, Home, Talk and the playback keys act on the **press**, once per press, and never wait for a release, because a car may not send
one ([source](../link/PROVENANCE.md#real-car-behaviour-from-the-earlier-projects-evidence-2026-12)). A repeated down within 1.5 s counts as the same press. A
Talk press within 1 s of the last one is ignored, so a bouncing key can't open and close Talk.

**The knob, the pad and Enter (`CarFocusInput`, `FocusKeys`).** A turn is Tab (Shift+Tab to the left) once per step, and a tilt moves once for every down. They go
into the car screen's own views as `KeyEvent`s. `CarInputMode` is `Touch` after a touch, so nothing stays lit, and `Keyboard` after a key.

**Picture and touch correction.** A car's touchscreen may span the shown picture or the whole frame, and the car doesn't say which. The app stores a
`PictureCorrection` per car and passes the lookup in `CarProjectionConfig.session`. `LocalCarTouch` changes the touch reading at once; a size applies from the next
connection.

## Reply audio

`playReply(pcm, source)` accepts 16-bit PCM, mono or stereo, at any rate. `PcmConverter` converts it to the car's media-sink format by linear interpolation with no
low-pass filter: clean enough for speech, but a bright source can alias. Ask the synthesiser for the car's own format to bypass it.

Packets go out as fast as the car acknowledges them, which can be ahead of its speakers. So a reply ends only after the length of what was sent plus 200 ms for the
car's buffer, which is a guess. A reply the car interrupts stops for good.

## Sensors and link liveness

`CarProjection.sensors`, `timedSensors` and `liveness` are **hot, with no replay**, because a stored batch would be taken for fresh. Subscribe once at app start.

- **Liveness** fires for every message from the head unit. The session pings after 0.5 s of silence, so an idle link is heard at least that often plus the reply time.
- **Car data versus link.** `lastCarDataAtMs` moves only for messages on the sensor channel, so a driving monitor can tell "link alive, car data stopped". Cars send
  sensors on change, so read silence together with `sensorChannelEvents`: `Started` (quiet means unchanged) or `Unavailable` with a typed reason.
- **Receipt times** are taken by the session's reader the moment a message is whole, on `SystemClock.elapsedRealtime()`. That is **not** the time base of
  `System.nanoTime`, which stops in deep sleep and which `:vehicle`'s `MonotonicClock` reads. The app must give `:vehicle` an elapsed-realtime clock.

## What the head unit says about itself

`ProjectionState.carIdentity` is set when service discovery completes. All its fields can be null. `carMarks` has what else tells a car from another: the fingerprint
of the certificate it proved to hold the key of, the Bluetooth address it states and, over wireless, the paired device. `:app` uses them to [know a car
again](../docs/PRIVACY_AND_SECURITY.md#apps-in-the-car-while-your-phone-is-locked).

`carKey()` builds a stable key for per-car settings from make, model, year and head unit, without the software version, so that an update doesn't make the car look
like a different one. The text identifies the car: nothing in `:car` logs it, and the app shouldn't.

`audioFormats` and `pictureOffer` say what the car offers before anything is opened.

## Identity flow

`IdentityDocuments` reads a PKCS#12 file or a PEM certificate and key (256 KiB cap). `vault.import()` validates first, then seals with AES-256-GCM (Keystore key,
non-exportable) into `noBackupFilesDir/car-identity/`, atomically replacing any old identity. All input arrays are wiped. `vault.status` exposes only metadata.
`vault.remove()` deletes file and key and verifies both. `vault.create()` makes a self-signed certificate (`:link`'s `SelfMadeIdentity`).

**Tradeoff:** the key needs no user authentication or unlocked device, because the USB link must start while the phone is locked. Anyone running code as this app can use
the key, but not extract it. Each session re-imports and validates the identity, and destroys it when it ends. No identity is ever bundled or downloaded.

## Simulated head units

`:headunit-sim` has two behaviours. **Bench-like** is written from the same notes as `:link`. **Real-shaped** (`HeadUnitProfile.REAL_SHAPED`) is derived from the earlier
project's evidence about one car: codec on the formats only, no codec-config acknowledgement, focus granted late and revocable, Talk as a press with no release. JVM
tests run against both; the device tests take `-e headUnit bench|real`.

```sh
./gradlew --offline :car:assembleDebugAndroidTest
adb install -r -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
adb shell am instrument -w -r -e headUnit real -e timingSessions 10 \
    dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner
```

In debug builds, `startActivity(CarBench.launchIntent(context))` opens a bench that runs the real session, output and input with no car and no computer. For TCP mode, run
`adb reverse tcp:5277 tcp:5277` and `./gradlew --offline :headunit-sim:runSimulator` on the computer.

## Pre-flight: is another app the car's default?

With Google's Android Auto chosen as Android's default for the car's accessory ("Always"), Android never hands Autobahn the car, and no session exists to explain it.
`CarProjection.preflight(context)` (off the main thread) reports what Autobahn can see with no special access. A finding marked `known = false` means Autobahn couldn't look;
it's neither a problem nor an all-clear.

| Finding | Code | What the user is told |
| --- | --- | --- |
| A car is listed, no permission yet | L02 | Plug in again and choose Autobahn when Android asks, or Connect via USB and Allow |
| An accessory that isn't a projection head unit | L01 | Use the car's phone projection USB port |
| Another app can take the car (its `<usb-accessory>` filter matches, or it's Android Auto) | L01 | If that app opens when you plug in, it is the default: Settings > Apps > (app) > Open by default > Clear default preferences, then plug in again and choose Autobahn |
| The phone doesn't declare USB accessory mode | L01 | This phone can't connect to a car over USB |

There is no public API to see or change another app's default, and that choice belongs to the user.

## Cannot be done as an ordinary app

Keeping the car display drawing if a phone pauses app virtual displays with its own screen: `OWN_DISPLAY_GROUP` and `ALWAYS_UNLOCKED` need permissions no ordinary app can
have. The [companion](../windows/README.md#while-the-phone-is-locked) can do that for the apps in the car's windows, not for this display. On the emulator it went on drawing
behind a PIN, with the phone's screen on and off.
