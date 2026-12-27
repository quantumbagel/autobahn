<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:car` — projecting Autobahn onto a car screen

> **USB and manual wireless projection are implemented but unverified on real head units: neither has connected to a
> car. A simulator pass is not car compatibility.** The instrumented suite runs against `:headunit-sim`, most recently
> on an API 37 emulator ([2026-12-24](../docs/evidence/app/emulator-api37-20261224/README.md)). The only hardware
> measurements cover the encoder and frame pacing, on a Tab S11 with a simulated receiver
> ([2026-12-20](../docs/evidence/car-link/tab-s11-api37-20261220-pacing/README.md)). The emulator has no USB accessory
> support. A production head unit also needs an authorized projection identity, which an ordinary app cannot make
> (**blocked** without one).

This module is ordinary app code for stock Android 10+. It uses no ADB, root, shell commands, helper process, hidden
APIs, boot receiver, file polling or loopback daemon. Autobahn as a whole needs more: App windows and its companion,
which require Android 12+. Until those are set up, the car display only says to finish setup on the phone.

`:car` depends on `:link`, coroutines, AndroidX core/lifecycle/activity and Compose UI, and never on `:app`, `:core`,
`:vehicle` or `:assistant`. Run the JVM tests with `./gradlew --offline :car:testDebugUnitTest`; the simulator-driven
ones run against both simulated units. The instrumented suite takes `-e headUnit bench|real` (26 passed and 5 skipped by
design on 2026-12-24). Its commands are [below](#bench-like-and-real-shaped-simulated-head-units).

| Package | Owns |
| --- | --- |
| `identity` | Vault: SAF import, validation (`:link` `IdentityImporter`), AES-GCM with a Keystore key, replace, expiry, remove, `ProjectionIdentitySource` |
| `usb` | Accessory filter + no-UI attach activity, permission, `openAccessory` → `StreamTransport`, step log → distinct explanations (L01 sub-cases, L02, L03 …) |
| `wireless` | Paired Bluetooth selection, RFCOMM, local Wi-Fi request and network-bound TCP socket ([UUID source](PROVENANCE.md)) |
| `output` | Encoder planner (pure) and probe, load reduction for heat, memory and a slow link, `MediaCodec` H.264 with an input surface, the video pump, private `VirtualDisplay`, `Presentation` hosting the app's composable, redraw policy |
| `input` | Car touches → `MotionEvent`s dispatched into **our own** views (no injection), keys → Back dispatcher / `onHome` / `onTalk` |
| `audio` | Reply PCM to the car's media sink; the car microphone as a `Flow` |
| `history` | The last 20 attempts on disk (`ConnectionHistory`), one record per attempt (`AttemptRecorder`), the shareable text (`ConnectionReport`) |
| `service` | `CarProjectionHost` (one link, per-session parts, ordered teardown), `CarProjectionService` (connectedDevice FGS + Stop) |
| `src/debug/.../bench` | In-process bench: simulator + real session/output/input; optional loopback TCP. Not in release builds |

## Startup sequence and timeline marks

**Wireless (experimental).** This has not been tried with a radio or a car; see the [parked
check](#parked-2026-accord-wireless-check). Selecting a paired car starts `CarProjectionService`. `WirelessAttempt`
opens Bluetooth RFCOMM, uses `:link`'s WPP exchange to get the car's WPA2-Personal network and private IPv4 endpoint,
then requests local-only Wi-Fi. Only the TCP socket uses the returned `Network.socketFactory`. `WIRELESS_HANDOFF` feeds
the same `CarSession` that USB uses, described below. Stop or failure closes the sockets and releases the network
request. Wireless never starts automatically or while the phone is locked.

Only one session can run at a time. Plugging in a cable does not interrupt wireless: the notification and the phone
offer **Switch to USB**, which says goodbye on the wireless session and continues over the cable. To go the other way,
disconnect USB first. `KnownCars` keeps the Bluetooth address and name of each car that has shown a picture over
wireless (private preferences, newest eight, forgettable), so the app can offer "Connect to …" in one tap. It never
starts a connection by itself.

**Simulated on the JVM:** `WirelessAttemptTest` feeds in synthetic setup frames and substitutes a loopback network for
Wi-Fi. The resulting TCP socket drives `LinkController` and `TcpRunner` with a throwaway identity, a synthetic frame and
a return tap. The test also covers cleanup after Stop during a blocked negotiation and after a Wi-Fi rejection. It does
not test Bluetooth, a Wi-Fi radio, the Android service or a vehicle.

Setup has a 90-second deadline, including approval; the TCP dial has its own 8-second limit. If the receiver restarts
setup or drops RFCOMM before the phone has joined its Wi-Fi, the attempt ends. After that only the TCP socket and the
Wi-Fi network matter, and losing Bluetooth ends nothing. The CPU is held awake from the first setup step to the end of
the connection (`WakeHold`, one lock with several holders). `WirelessProjection.obstacle` reports a missing permission,
Bluetooth off or Wi-Fi off (`WirelessProblem`), and the app shows a button to the matching Android setting beside each.
Reading whether Wi-Fi is on needs `ACCESS_WIFI_STATE`, a normal permission.

**USB.** Cable → `AccessoryAttachActivity` (finishes at once) → `CarProjectionService` foreground
→ `LinkController`: `ATTACH` → permission (if not granted with the intent) → identity read from the vault → `openAccessory` (`USB_HANDOFF`) →
`CarSession`: `VERSION_REQUEST`, `SECURE_CHANNEL_UP`, `NEGOTIATION_DONE`, `INPUT_BOUND`, `DISPLAY_READY` → on
`VideoReady` the host builds the output: **serial** (default: encoder, then display on its surface, then presentation)
or **concurrent** (display + presentation while the encoder starts, surface attached after) → `ENCODER_READY` →
`FIRST_FRAME_SENT` / `CODEC_CONFIG_ACKNOWLEDGED` / `FIRST_FRAME_ACKNOWLEDGED` → `FIRST_WORKING_TAP` (only when a
view consumed the DOWN and the gesture ended with UP).

`FIRST_FRAME_ACKNOWLEDGED` is the first acknowledged _picture_. `CODEC_CONFIG_ACKNOWLEDGED` is the car's first
acknowledgement of any video message after a codec configuration was sent (an acknowledgement carries no message
identity). On a car that never acknowledges configurations, the two marks are the same acknowledgement. The earlier
project's car behaved that way, and so does the real-shaped simulator.
`OutputMarks` adds encoder-ready, renderer-shown and output-ready after video-ready.

On the emulator (simulated receiver, in-memory link), the medians were about 130–155 ms from version request to first
acknowledged frame and 190–210 ms to first working tap. Serial and concurrent did not differ beyond run-to-run noise.
The full timing run (`TimingRunTest.oneConfiguration`) is in
`docs/evidence/car-link/emulator-api37-20261219-endurance/`. For each configuration (serial and concurrent, wide and
compact) it has 30 warm sessions and 30 cold ones, each cold session the first of a freshly started test process. It used
an emulator (API 37, userdebug), a simulated head unit, an in-memory link and a test composable, so it says nothing about
a real head unit, USB or wireless.

Frames reach the encoder only when the UI draws. That means a frame on each change, a tail redraw 120 ms after a burst,
an idle redraw about once a second, and a forced keyframe at least every 2 s so that a late reader can still decode a
still screen. `KeyframeRequested` resends the codec config before the next keyframe. Picture placement follows `:link`'s
geometry: the display is the frame (e.g. 1920×1080), the UI sits at the picture (1744×720 at +88+180), and the margins
are black.

**Frame pacing.** `:car` uses 60 fps if the receiver offers it at the selected geometry and the encoder reports support
at that size and Baseline level. Otherwise it stays at the 30 fps fallback. The bitrate ladder scales 1080p from 6 to 12
Mbit/s. `OutputMarks.encoderFps` is the configured rate, not measured throughput. `FramePacer` spaces early pictures
against absolute slots before the session takes the writer lock. It preserves codec timestamps and reference frames,
adds at most one 60 Hz refresh of intentional slack, and resets after idle or focus loss. It cannot fix late source
frames, slow hardware, USB stalls or receiver-side playback. See the [Tab S11
comparison](../docs/evidence/car-link/tab-s11-api37-20261220-pacing/README.md).

**Skipping unseen pictures.** The car screen's recomposer runs on `LimitedFrameClock`, which thins the phone's frames to
the encoder's rate. A 120 Hz phone therefore does not compose or animate the car screen twice for every picture sent.
While the car shows its own screen, the clock drops to once a second. Views and hosted apps that draw by themselves are
not on that clock; `KEY_MAX_FPS_TO_ENCODER` still drops their excess frames. Simulated: `FrameLimitTest`.

**Heat and memory (`LoadGovernor`, `LoadSignals`).** While pictures are being made, Android's thermal status and
low-memory flag decide what to cut back, one step at a time (20 s apart, 5 s when the heat is severe). Simulated:
`LoadGovernorTest`, `LoadSignalsTest`, `VideoPumpTest`, and `LoadStepsTest` in the emulator suite, which skips its 60
fps case where the encoder cannot make 60.

| Thermal status | Step | What changes |
| --- | --- | --- |
| light | `APPS_SLOWER` | the app asks its hosted windows for 30 fps (a vote Android may ignore) |
| moderate | `PICTURE_SLOWER` | a new encoder at 30 fps and 60 % of the bitrate, swapped in like a replacement for a failed one (`VideoPump.replaceEncoder`) but not counted as a failure; an encoder already at 30 fps only has its bitrate lowered |
| severe or worse | `FEWER_APPS` | the app closes the apps it keeps out of sight |

Each step back up takes three minutes of a cooler phone. Low memory closes the kept apps at once, whatever the heat. A
reconnect keeps the current step. `ProjectionState.load` is the current state; `loadChanges` lists this attempt's steps.

**Bitrate follows the car (`BitrateControl`, simulated).** `CarSession.takeVideoAckDelay()` reports once a second how
long the car took to confirm pictures. Two readings in a row above 300 ms, or one above a second, cut the bitrate by 40
%. Ten seconds below 150 ms give a tenth back. The bitrate stays between a fifth of the plan and the full plan. It is
passed to the running codec as a parameter; a codec that ignores it carries on unchanged. These limits were chosen, not
measured on a car.

**Encoder choice and the stream check (simulated: `EncoderPlannerTest`, `StreamCheckTest`; the instrumented
`CounterRoundTripTest` also reads the SPS).** The car offers H.264 Baseline only, so every configuration tried names a
Baseline profile: Constrained Baseline first where the encoder lists it, then Baseline. The fallback drops only the
level (then 60 to 30 fps), never the profile, and an encoder that lists no Baseline is not tried. Encoders from
`MediaCodecList` are ranked by capability for the exact frame: size with the codec's alignment, usable VBR or CBR,
hardware before software, and the wanted rate. Aliases are left out. CBR is requested only from an encoder without VBR.

After configuration, an output format naming another profile is refused. Before anything is sent, the emitted codec
configuration must hold an SPS and a PPS (two buffers are joined), and the SPS must say profile_idc 66 at the car's
frame size (1080 lines cropped from 1088). Anything else ends the session with a typed `ProjectionState.outputProblem`
and an L09 explanation ("This phone couldn't make the picture", naming the encoder) instead of a stream the car may
reject.

`OutputMarks.encoderName` / `encoder` (codec, hardware or software, size, rate, profile, level) and `streamVerified` are
in the public state and in the timing JSON (`TimingRunTest`'s `encoder`); `:link`'s timeline holds marks only. Which
encoder a phone picks (the MediaTek test tablet included), and whether a car accepts its stream, is **implemented but
unverified**.

## When the encoder, the screen or a handler fails

A failure must never leave a frozen picture on a session that looks healthy. This is simulated (`VideoPumpTest`,
`EventGuardTest`) with a fake encoder; no codec has been made to fail on a phone, so it is **implemented but
unverified**.

- **Encoder** (`VideoPump`): a codec is released and replaced once if it throws, ends its stream by itself, or produces
  nothing for 5 s while the screen kept drawing. The new one starts with its codec configuration and a keyframe;
  pictures it makes before that keyframe are not sent. If the new one cannot be made, or fails within 30 s, the session
  says goodbye and ends with `OutputProblem.Kind.ENCODER_STOPPED` ("The picture stopped"). `VideoStats.encoderRebuilds`
  counts replacements.
- **Our screen** (`CarScreen`): an exception in a running composable stops Compose's recomposer, so the UI is composed
  again from scratch, once. A second failure within 30 s ends the session as `SCREEN_FAILED`. Implemented but
  unverified.
- **One event** (`EventGuard`): an exception while handling a touch, key or other car event loses that event, never the
  process or the collector. A failed touch also cancels the open gesture. A failure in an event the picture depends on
  (video ready, focus back, keyframe request) ends the session with a reason. `ProjectionState.handlerFailures` counts
  these failures.

## Connection history

`AttemptRecorder` writes one `ConnectionRecord` per attempt to `noBackupFilesDir/car-history/attempts.bin` (newest 20),
including reconnects and wireless setups that never became a session. A record holds numbers, fixed words and the
codec's name: time, transport, furthest step, code and typed cause, step and startup timings, the car's version and TLS
offer, the shape of its service list, message ids and sizes, the lowest bitrate, and each step taken for heat or memory.

The car's make, model and year are stored beside that and appear in `ConnectionReport.text` only with `includeCar`. The
report is written line by line from those fields, so a new field is not shared until someone adds a line for it. The
bench and tests record nothing. Simulated: `ConnectionHistoryTest`, with a car whose service list carries an address,
serials and names.

## Waiting for the car's screen (video focus)

A car may start on its own screen (reverse camera, radio, "start projection automatically" off) and switch to the phone
later, or take its screen back mid-session. `:link` then keeps the session alive with no deadline
(`CarSession.awaitingVideoFocus`). `ProjectionState.phase` becomes `WAITING_FOR_CAR_SCREEN`, `waitingForCarScreen` is
true, and the notification reads "Connected. Waiting for your car to switch back." The [video focus
policy](../DECISIONS.md#projection) is **simulated** in `CarScreenWaitTest` on the JVM, against both receiver
behaviours, and in `CarScreenFocusTest` in the emulator suite:

- **Before the first picture, nothing is built.** The encoder, display and presentation start only on `VideoReady`,
  which `:link` sends when the car first shows the phone. A car on its reverse camera therefore costs no encoder power,
  but output startup (encoder, display, presentation) has to wait until the car switches.
- **Focus taken away mid-session:** the display stops drawing into the encoder (its surface is detached), the idle
  redraw and periodic keyframe requests stop, an open gesture is cancelled and car touches are ignored. Keys still
  reach the app (Talk works by voice while the car shows its own screen).
- **Focus back:** the surface is attached again and the session's keyframe request is honoured. The codec configuration
  goes out first, then a sync frame. Any keyframe sent first after a focus loss has the configuration before it.

## Lifetime

| Situation | What happens | Evidence |
| --- | --- | --- |
| Phone locked | USB attach activity runs over the lock screen; the private display keeps drawing | observed-on-emulator (insecure keyguard only); secure PIN lock: **unknown** |
| Screen off | Partial wake lock while a session runs; display not paused, frames and taps continued | observed-on-emulator; phones/OEMs: **unknown** |
| Swiped from recents | The foreground service keeps projecting (`onTaskRemoved` does nothing) | implemented-unverified; OEM task killers: unknown |
| Process death | `START_NOT_STICKY`: nothing restarts; the car sees the link end; the microphone is never reopened. The next attach (or "Connect via USB" if still plugged in) starts a fresh session | implemented-unverified |
| Reboot | No boot receiver. The next cable attach starts the session if the user ticked "Always open". Before the first unlock the app (not direct-boot aware, vault in credential-encrypted storage) cannot run | implemented-unverified; first-unlock behaviour: unknown |
| Stop / detach / failure | Teardown in order: startup, input (CANCEL), microphone, reply, video pump, presentation, display, encoder, wake lock, identity | observed-on-emulator (10 cycles, every startup step) |

**The accessory's bytes (simulated: `AccessoryStreamsTest`, `AccessoryReuseTest`; fake descriptor calls).** The
descriptor is read and written with `Os.read`/`Os.write` (`AccessoryStreams`). `FileInputStream` on Android turns a
zero-byte read into end of stream; here a zero-length USB packet is retried, not taken for a detach. Reads ask for 16
KiB, and each protocol frame is one `write(2)` (a short write is finished, and counted). An errno arrives as the
IOException naming it, so EIO/ENODEV still count as the car going away. The streams do not own the descriptor: it is
closed only through the `ParcelFileDescriptor`, and that close is what wakes a blocked read.

**Re-opening without a replug is refused.** Once a session in this process has opened a handle, it is not opened again
until Android reports the car attached or detached again, because the accessory driver may hand a new session the old
one's unread bytes. "Connect via USB" after such a session explains "Plug in again" (L01). The alternative was to
discard bytes until a version request; it was rejected because it means guessing frame boundaries in leftover bytes. A
new process starts with nothing opened, so the driver's leftovers after a process death are not covered. All of this is
**implemented but unverified**: USB has never run.

**Starting the service (simulated: `ForegroundStartTest`, fakes for the platform calls).** Both `startForegroundService`
(USB attach, "Connect via USB" or wireless selection) and `startForeground` (first thing in every `onStartCommand`, also
on the paths that end at once) are guarded. A refusal (Android 12+ background start, Android 14+ missing
`connectedDevice` prerequisite, anything else thrown) becomes a typed `ForegroundOutcome.Refused`, shown in
`CarProjection.state` as an L01 explanation ("Android didn't let Autobahn start"). The service then stops itself without
a crash. From AOSP, a refused `startForeground` should let the service stop without Android's "did not call
startForeground" crash; that is **implemented but unverified** on a phone.

The type is `connectedDevice` on every level. From Android 14 it needs `FOREGROUND_SERVICE_CONNECTED_DEVICE` and one
listed prerequisite, which the declared `CHANGE_NETWORK_STATE` (a normal permission) satisfies. `onTimeout` (Android
14/15+, not expected for this type) ends the session and the service. `onDestroy` releases everything, also after a
swipe from recents when Android chooses to destroy the service. A low-memory kill runs no code: the kernel closes the
accessory and the car sees the link end.

**Reconnecting after a drop (simulated: `ReconnectAfterDropTest`, `LinkMachineTest`, `WirelessAttemptTest`,
`ProjectionAdmissionTest`; the service, a real cable and a real radio: implemented but unverified).** When a working
connection drops (silence, a broken or ended stream, unreadable data, pictures no longer confirmed), `:car` makes at
most three full attempts to bring it back, 1, 3 and 6 s apart. Each is a new accessory connection, or for wireless a
whole new Bluetooth, Wi-Fi and TCP setup (45 s each), followed by a new session. A connection that then holds for a
minute gets its three attempts back.

There is no reconnect after Stop, a detach Android reports, the car's goodbye or a refused certificate, or for a first
connection that never came up. The microphone stays closed. The phase and the notification say "Reconnecting"
throughout, then "Reconnected" or "Connection lost" with what dropped. An attempt over USB may reuse the same accessory
without a cable event; anything the old session left in the driver can only make that attempt fail.

Each USB cable event starts one session, with at most 5 automatic starts per minute (`AttachThrottle`); after that the
user has to start it. An attach that arrives while another connection is running or ending is kept (`usbStart`) and used
once that connection has ended by itself, unless Stop came after the attach or the car said goodbye. A receiver
registered for the life of the process notices a cable pulled between sessions, so "Connect via USB" works after a
replug whose attach went to another app.

The attach activity must be exported because Android starts it, so any app can start it with any extras. It acts only on
`USB_ACCESSORY_ATTACHED`, and only for an accessory that `UsbManager.accessoryList` lists and that passes the car
filter. It then passes on Android's own instance (`AttachCheck`). Anything else is dropped without starting the service.
While a USB connection is claimed (not just waiting for a cable), the service only notes an attach
(`UsbObservation.AttachIgnored(LINK_LIVE)`) and never replaces the accessory the detach receiver matches against. The
USB step log keeps the newest 64 entries.

**USB permission (simulated: `PermissionWaitTest`).** When the accessory arrives without permission ("Connect via USB",
or a car chosen without "Always"), Android's prompt shows on the **phone's** screen. The wait ends when the prompt is
answered (granted or denied), when the accessory detaches, after a minute with no answer, or when the link stops waiting
(Stop, the service ending). Each is recorded as its own `PermissionOutcome` (`UsbObservation.PermissionAnswered`), and
both receivers are unregistered on every path. A denial and an unanswered prompt are both L02 but have separate
explanations ("No one answered the USB prompt").

The `PendingIntent` is explicit (package set) and mutable, because `UsbManager` must add the answer to it:
`FLAG_MUTABLE` from Android 12, which Android 14 permits only for an explicit intent. Receivers are registered as not
exported through `ContextCompat` (Android 13+ flag, a signature permission before). Autobahn has never shown the prompt
on a phone (**implemented but unverified**). Once permission is granted, the identity lookup and the open together get
15 s. A blocked Android call can outlive its deadline; whatever it returns after Stop, a detach or a deadline is
discarded (`AcquisitionTest` in `:link`).

## Plugging in the app

```kotlin
// Application.onCreate (so it is in place again after process death):
val vault = AndroidIdentityVault.create(this)                       // off the main thread
CarProjection.install(CarProjectionConfig(
    ui = CarUi(content = { Dashboard() }, keys = object : CarKeyListener {
        override fun onHome() = goHome()                          // never routed to Android's Home
        override fun onTalk(event: TalkEvent) = talk(event)       // act on Pressed; Released(heldMillis, longPress) only reports
    }),                                                             // car Back → the app's ordinary BackHandler
    identitySource = VaultIdentitySource(vault),
    carModeEnabled = { settings.carScreenChosen },
    onFailure = problems::record,                    // what nothing else handled: told, and the rest of the session goes on
    onPictureFailure = recovery::pictureFailed,      // before the content is composed again, so its cause can be left out
))
CarProjection.state.collect { }        // phase, explanation (code, title, sentence, actions), stats, resources
CarProjection.state.value.carIdentity?.carKey()   // "car:make=…;model=…;year=…" once discovery completed; null before
CarProjection.state.value.audioFormats       // microphone format, playback sinks, reply format: known before opening anything
CarProjection.state.value.surface              // SurfaceStatus(generation, phase, sequence): STARTING, SHOWING, RELEASING, RELEASED
CarProjection.surfaceEvents.collect { e -> }  // the same phases, each once, in order
CarProjection.sensors.collect { batch -> }   // head-unit speed, gear, parking brake, driving status, night mode, fuel, odometer, outside temperature
CarProjection.liveness.collect { count -> }  // fires for every message heard from the head unit (any channel)
CarProjection.carDataLiveness.collect { n -> } // fires only for car data (sensor batches / errors), never for pings or acks
CarProjection.sensorChannelEvents.collect { e -> }  // per sensor type: Started, or Unavailable(reason) (no gear vs quiet gear)
CarProjection.sensorStatus.value             // the latest of those per sensor type, this session; empty without one
CarProjection.timedSensors.collect { t -> }   // TimedSensorBatch(batch, receivedAtMs): stamp samples with receivedAtMs
CarProjection.lastHeardAtMs.value            // Long?: receipt time of the latest message (liveness), never backwards
CarProjection.lastCarDataAtMs.value          // Long?: receipt time of the latest car-data message
CarProjection.lookForCar(context); CarProjection.stop(context)   // a refused start is returned and explained, not thrown
CarProjection.preflight(context)       // off the main thread: is a car plugged in, may another app take it (see Pre-flight)
CarProjection.state.value.waitingForCarScreen // the car shows its own screen (Phase.WAITING_FOR_CAR_SCREEN)
CarProjection.state.value.outputProblem       // typed: why this phone could not make the car's picture
CarProjection.playReply(pcm)           // PCM already in CarProjection.replyFormat; a new reply interrupts the old one
CarProjection.playReply(pcm, source)   // any 16-bit mono/stereo PCM at any rate: converted to the car's format first
CarProjection.canPlayReply(source)     // false when no media sink or the format cannot be converted (then Refused)
CarProjection.openMicrophone().collect { frame -> }  // closes on cancel, Stop, detach or failure
```

**Keys (`KeyRouter`, simulated).** Back, Home, Talk and the playback keys (play, pause, play/pause, next, previous:
`onMedia(MediaKey)`) act on the **press**, once per press, and never wait for a release. The earlier project's evidence
shows why: the 2023 Accord's voice key arrived six times as a down with no up. A repeated down counts as the same press
while it comes within 1.5 s of that key's previous down. After 1.5 s of quiet, a press whose release never came is over,
so nothing stays latched.

Talk is rate-limited: a press within 1 s of the last Talk acted on is ignored along with its release, so a bouncing key
cannot open and close Talk. The car's long-press flag decides nothing; `TalkEvent.Released` is reported only when the
car sends a release. The router is reset at each session's video start, on focus loss and at the end.
`CarKeysOverSimulatorTest` runs it against both simulated behaviours (press and release; Talk as a press only).

**The knob, the pad and Enter (`CarFocusInput`, `FocusKeys`; simulated).** A head unit whose input service has keys but
no touchscreen still gets its input channel, without the "touch may be lost" hint. A turn is Tab (Shift+Tab to the left)
once per step, and a tilt moves once for every down. A press keeps both edges, with a release made up after 1.5 s for a
car that sends none. They go into the car screen's own views as `KeyEvent`s, as touches do.

`CarInputMode` is the content's `LocalInputModeManager`: `Touch` after a touch, so nothing stays lit, and `Keyboard`
after a key. While nothing has focus, a key is not delivered; it only increments `asked`, and the content then puts the
focus somewhere and reports that in `hasFocus`. `FocusKeysTest`, `KeyRouterTest` and `:headunit-sim`'s `KnobCarTest` run
on the JVM, and `KeysTest.aCarWithoutATouchscreenIsDrivenByItsKnob` in the emulator suite. No car with a knob has been
connected.

The app's manifest must reference `@xml/car_data_extraction_rules` (`dataExtractionRules`) and
`@xml/car_full_backup_content` (`fullBackupContent`).

`POST_NOTIFICATIONS` is optional. Without it (the Android 13+ default), Android hides the projection notification and
its Disconnect, and projection still runs. The app asks for it on its Car screen page when the user turns the car
display on or taps "Connect via USB", never at app start or on Home. The connection attempt goes ahead whatever the
answer. While notifications are off, that page has a row to turn them on, and **Stop car display** stays there.

`LocalCarVideoFormat` gives the content the car's picture size and density.

## The car picture's lifecycle (`SurfaceLifecycle`)

`ProjectionState.surface` (and `CarProjection.surfaceEvents`, one event per transition) reports where the car picture
is, so the app does not have to infer "nothing of ours is on the car" from the resource counters. Each session
(`generation`) goes through these phases in order, each once:

- `STARTING`: video is ready; the encoder, private display and presentation are being started.
- `SHOWING`: the presentation is shown and the encoder is running. Skipped when the session ended first.
- `RELEASING`: teardown began (Stop, detach, failure or the service going away).
- **`RELEASED`**: the session **has ended and** its presentation, virtual display and encoder are released, whichever of
  the two came last. Published exactly once per session.

A session that ended before it built a picture (a refused negotiation, no video) gets just `RELEASED`, when it ends. An
attempt that never became a session (permission denied, no accessory) produces no events. `NONE` and `RELEASED` both
mean nothing of ours is on the car; `SurfaceStatus.isUp` is true only from `STARTING` to the end of `RELEASING`.

`state.surface` is the reliable value: a slow collector still ends on the right one. The event flow is hot, without
replay, and best-effort for a collector that falls 64 events behind. The numbers are per host, and a restarted service
numbers its sessions from 1 again, so pair `generation` with `sequence`. Unit tests with fake components check the
ordering for a detach during every startup stage of both startup modes, in both orders of "session ended" and "teardown
done".

## Reply audio in any 16-bit format (`PcmConverter`)

`playReply(pcm, source: AudioConfig)` (and the `Flow<ByteArray>` overload) accepts 16-bit PCM, mono or stereo, at any
sample rate, and converts it to the car's media-sink format (`replyFormat` / `audioFormats.reply`) before sending. A
reply already in that format is sent untouched.

The converter (`audio/PcmConverter`, pure Kotlin) mixes channels (stereo to mono is the average, mono to stereo repeats
the sample) and resamples by **linear interpolation between the two nearest frames with no low-pass filter**. That is
clean enough for speech and notification sounds and costs almost nothing, but it is not hi-fi. Upsampling adds faint
images above the original band. Downsampling (48 kHz to 16 kHz) does not remove content above the new Nyquist frequency,
so a bright source can alias. When quality matters, ask the synthesiser for the car's own format to bypass the
converter.

It works on streams: a chunk may end in the middle of a frame, and the output does not depend on the chunking. It never
overflows, and its output length is within one frame of the input length times the rate ratio. Formats other than 16-bit
with one or two channels have no converter: `canPlayReply(source)` is false and the call returns `ReplyOutcome.Refused`
with nothing sent and audio focus not requested (no new `ReplyOutcome` case, so existing `when` expressions still
compile). `Completed(bytes)` counts the bytes sent to the car, in the car's format.

Packets go out as fast as the car acknowledges them, which can be ahead of its speakers. A reply therefore ends (stream
stopped, focus released, `playReply` returns) only after the length of what was sent plus 200 ms for the car's own
buffer. That margin is a guess, not a measurement. A reply the car interrupts stops for good: audio focus granted late,
or after Stop, never starts it again (`ReplyInterruptionTest`).

## Sensors and link liveness

`CarProjection.sensors: SharedFlow<SensorBatch>` carries the head unit's sensor batches (the same ones `CarSession`
emits as `CarEvent.Sensors`), across sessions. It is **hot, with no replay**, because a stored batch would be taken for
fresh. You only see what arrives after you subscribe, so subscribe once at app start. A slow collector skips to recent
batches; the link's reader is never blocked.

`CarProjection.liveness: SharedFlow<Long>` fires for every message received from the head unit on any channel. Its value
is that session's running count, and a collector that is behind sees the newest. The link's own keepalive is 10 s by
default, too slow for watching a link, so `CarProjectionConfig.DEFAULT_SESSION` pings after 0.5 s of silence
(`SessionTimeouts.withLivenessKeepalive()`). An idle link whose head unit answers pings is then heard at least every 0.5
s plus its reply time, so reporting "alive" every 2 s is safe. A head unit that answers no pings and sends nothing else
looks silent. Pass your own `session = SessionConfig(...)` to change it (and keep your own keepalive).

**Car data versus link.** `liveness` keeps ticking on the keepalive's ping answers even when the car has stopped sending
data. `CarProjection.carDataLiveness` fires only for messages the head unit sends on its own on the sensor channel
(batches and sensor error reports), so a driving monitor can tell "link alive, car data stopped".

Cars send sensors on change, so read silence together with `CarProjection.sensorChannelEvents` / `sensorStatus`. For
each sensor type these give `SensorChannelEvent.Started` (quiet means unchanged) or `Unavailable` with a typed
`SensorUnavailableReason` (not offered, sensor channel refused, unanswered or closed mid-session, start rejected or
unanswered within 3 s, error reported). `sensorStatus` is cleared when a session discovers the car and when it ends. The
`:vehicle` module is expected to adopt these; nothing in `:car` decides policy from them.

**Receipt times.** The session's reader takes the time the moment a message is whole, not when a
consumer gets to it. That time is carried through in:

- `CarProjection.timedSensors`: `TimedSensorBatch.receivedAtMs`, the same batches as `sensors`.
- `SensorChannelEvent.atMs`: the receipt time of the message that decided it, or the deadline instant for the
  `*_UNANSWERED` reasons.
- `lastHeardAtMs` / `lastCarDataAtMs`: `StateFlow<Long?>`, the receipt time of the latest message behind `liveness` /
  `carDataLiveness`. A conflated or slow collector gets the newest time, and the value never goes backwards. Compare it
  with now; it is not a "fresh" flag.

**Clock:** the host's sessions (the service's and the debug bench's) run on `SystemClock.elapsedRealtime()`
(`ELAPSED_REALTIME`, CLOCK_BOOTTIME, ms since boot including deep sleep). That is **not** the time base of
`System.nanoTime` / `SystemClock.uptimeMillis` (CLOCK_MONOTONIC, stops in deep sleep), which is what `:vehicle`'s
production `MonotonicClock` reads. The two agree only until the phone first deep-sleeps. The app must therefore give
`:vehicle` an elapsed-realtime clock (or convert) before passing these times to `onLinkAlive(receivedAtMs)`,
`onCarDataAlive(observedAtMs)` and sample times, and verify it.

Each session's reader reports the count straight into the flow (`LinkController(onMessageReceived = …)`), so following
liveness costs no coroutine and nothing of a session outlives it. Until 2026-12-19 the host followed each session's
`messagesReceived` with `collectLatest`. One coroutine kept collecting (and holding) the ended session until the next
attach, beside `collectLatest`'s own three, so 9 were alive after every cycle against the 5 `LifecycleTest` had sampled.
`HostLinkCyclesTest` now pins 40 cycles on the JVM and `LifecycleTest.fortyCyclesDoNotGrowTheCoroutineCount` on the
emulator: the idle host has 4 coroutines after every cycle.

## What the head unit says about itself

`ProjectionState.carIdentity: HeadUnitIdentity?` (from `:link`) is set as soon as service discovery completes and
cleared when the next attempt starts, so it always describes the car of the latest session. Its fields are all nullable:
`make`, `model`, `year`, `headUnitMake`, `headUnitModel`, `softwareBuild`, `softwareVersion`, `displayName`. An _empty_
identity means the car said nothing. `:link` fills an identity part the top level leaves out from the head-unit info
block (field 17, never its vehicle id), so a unit that fills only that block is identified too.

`carKey()` builds a stable key for per-car settings from the non-null make, model, year and head-unit make and model
(trimmed, lower-cased, white space collapsed, delimiters and control characters removed, each part cut at 64
characters): `car:make=acme;model=roadster;year=2026`, or null when none is present. Software build and version and the
display name are left out so that an update does not make the car look like a different one.

The text comes from the car and identifies it. `HeadUnitIdentity.toString()` shows only which parts exist, nothing in
`:car` logs it, and the app should not log it at info level.

`ProjectionState.audioFormats: CarAudioFormats?` is set at the same moment, so a caller can prepare audio without
opening the microphone or playing anything. It holds `microphone` (the format the car's microphone will deliver; `null`
if it has none), `playback` (every PCM sink the car offers: stream type and formats, sample rate / channels / bits) and
`reply` (the media sink's first format, the one `playReply` plays into).

`ProjectionState.pictureOffer: CarPictureOffer?` is set then too. It holds the pictures and the touchscreen in the car's
list and, once a picture was started, which of them the car `accepted` (the ones a user can choose from).

## Picture and touch correction

A car's touchscreen may span the shown picture or the whole frame, and the car does not say which. The app stores a
`PictureCorrection` per car and passes the lookup in `CarProjectionConfig.session` (`SessionConfig.correctionFor`), so
the correction applies from the first picture. `LocalCarTouch`, given to the car UI, changes the touch reading at once.

The app's four-corner check uses both. It asks for a tap on a mark in each corner, works out which reading puts the taps
on the marks, and stores it for that car. A size or a one-pixel shift applies from the next connection. **Simulated:**
`PictureCorrectionTest`, `TouchCheckTest` and the app's `CarPicturesTest` run it against a simulated car whose
touchscreen spans the whole frame. The check page itself is implemented but unverified on a display.

## Identity flow

`IdentityDocuments.pkcs12(resolver, uri, passphrase)` or `.pem(resolver, certUri, keyUri)` reads the files (SAF
`OpenDocument`, 256 KiB cap). `vault.import()` validates first, then seals with AES-256-GCM (Keystore key,
non-exportable, header authenticated) into `noBackupFilesDir/car-identity/`, atomically replacing any old identity. All
input arrays are wiped. `vault.status` exposes only metadata: subject, issuer, validity, SHA-256, days left,
expiring-soon (30 days), expired, unreadable (key gone, damaged, tampered). `vault.remove()` deletes file and key and
verifies both.

**Tradeoff:** the key needs no user authentication or unlocked device, because the USB link must start while the phone
is locked. Anyone running code as this app can use the key, but not extract it. Each session re-imports and validates
the identity, and the host destroys it when the session ends. No identity is ever bundled or downloaded.

`vault.create()` makes a self-signed certificate (`:link`'s `SelfMadeIdentity`) and stores it through the same path,
marked `VaultMetadata.madeHere`; its key exists outside the sealed file only while that runs.
`vault.publicCertificate()` gives the certificate as PEM, never the key. If a car refuses a self-made certificate, the
explanation differs from the one for an imported certificate (`UsbExplainer.selfMadeRefused`, still L05). Simulated:
`IdentityVaultTest`.

## Bench-like and real-shaped simulated head units

`:headunit-sim` has two behaviours. **Bench-like** is its default, written from the same notes as `:link`.
**Real-shaped** (`HeadUnitProfile.REAL_SHAPED`) is derived from the earlier project's evidence about one car: version
4.1, codec on the formats only, no codec-config acknowledgement, focus granted late and revocable, microphone session 5,
encrypted auth complete, Talk as a press with no release, and unsolicited notifications. It is still **simulated**, not
a car.

The JVM tests that build sessions against the simulator (`HostLinkCyclesTest`, `CarDataLivenessTest`,
`CarKeysOverSimulatorTest`, `CarScreenWaitTest`) run against both (`SimulatedUnit`, JUnit `Parameterized`). The
instrumented suite takes `-e headUnit bench|real` (default `bench`). With `real`, its harness turns the wide presets
into `REAL_SHAPED` and other shapes into their real-shaped variant (`HeadUnits.of`). No test is bench-only; the two
whose expectations differ (Talk's release and the extra guidance sink) check which unit runs. Timing lines carry
`"headUnit"`. The real-shaped unit's late focus adds 1.5 s to every time measured from the version request.

```sh
./gradlew --offline :car:assembleDebugAndroidTest
adb install -r -t car/build/outputs/apk/androidTest/debug/car-debug-androidTest.apk
adb shell am instrument -w -r -e headUnit real -e timingSessions 10 \
    dev.quantumbagel.autobahn.car.test/androidx.test.runner.AndroidJUnitRunner
```

## Debug bench

In debug builds, `startActivity(CarBench.launchIntent(context))` opens `CarBenchActivity`. It runs the real session,
output and input with no car and no computer. You can connect wide, compact or real-shaped, watch the encoder, frames,
acks, taps and timeline, send taps, Back, Home and Talk, unplug, and stop.

The bench's host writes to the same `CarProjection.sensors` and `CarProjection.liveness` flows (`CarBench(publish =
true)`, the default), so a simulated drive (`sim.replay(SensorTimeline.SHORT_DRIVE)`) reaches the app exactly as a USB
car's sensors do.

For TCP mode, run `adb reverse tcp:5277 tcp:5277` and `./gradlew --offline :headunit-sim:runSimulator` on the computer.
The release AAR was checked to contain no `bench` or simulator class.

## Pre-flight: is another app the car's default? (simulated: `CarPreflightTest`)

With Google's Android Auto installed and chosen as Android's default for the car's accessory ("Always"), Android never
hands Autobahn the car, and no session exists to explain it. `CarProjection.preflight(context)` (off the main thread)
reports what Autobahn can see with no special access.

Whenever no link is live, including after "Connect via USB" ended without a car, the app's Car screen page says at the top
what to do about the cable that is in, or that none is. It looks again when the page comes back to the front and when a
car is unplugged. The findings that need attention (those with a code) are under "Connection help". Every finding, with
its code, is under "Connection details". A finding marked `known = false` means Autobahn could not look; it is neither a
problem nor an all-clear.

| Finding | Code | What the user is told |
| --- | --- | --- |
| A car is listed by `UsbManager` and Autobahn holds permission | — | It is plugged in; tap Connect via USB if nothing started |
| A car is listed, no permission yet | L02 | Plug in again and choose Autobahn when Android asks, or Connect via USB and Allow |
| An accessory that is not a projection head unit | L01 | Use the car's phone projection USB port |
| Nothing listed | — | When you plug in, choose Autobahn when Android asks and tick Always |
| Another app declares an accessory filter a car can match (read from its `<usb-accessory>` metadata), or is Android Auto, or its filter cannot be read | L01 | If that app opens when you plug in, it is the default: Settings > Apps > (app) > Open by default > Clear default preferences, then plug in again and choose Autobahn; Autobahn can't change this for you |
| Android Auto installed but not listed for the intent | — | That it is installed; not reported as a problem |
| The phone does not declare USB accessory mode | L01 | This phone can't connect to a car over USB |
| `UsbManager` or the app list could not be read | — | That it was not checked (`known = false`) |

Visibility comes from the manifest's `<queries>` (the accessory-attached intent, and Android Auto's package by name),
without `QUERY_ALL_PACKAGES`. The same app list feeds the L01 explanation after a failed look. Autobahn never tries to
change another app's default: there is no public API for it, and that choice belongs to the user. Whether Android's
chooser appears, and what a stored default does, on a phone with stock Android Auto is **implemented but unverified**
(no phone run yet).

## Cannot be done as an ordinary app (missing capability)

- Keeping the car display drawing if a phone pauses app virtual displays with its own screen: the flags that give a
  display its own power group or keep it unlocked (`OWN_DISPLAY_GROUP`, `ALWAYS_UNLOCKED`) need `ADD_TRUSTED_DISPLAY` /
  `ADD_ALWAYS_UNLOCKED_DISPLAY`. Not needed on the emulator; unknown on phones.
- Seeing or changing which app is the default USB handler: no public API. The pre-flight lists the apps that may take
  the car and sends the user to Settings > Apps > (app) > Open by default > Clear default preferences.
- Knowing that Android delivered the accessory to nobody: needs receiver-side observation.
- Other apps' audio to the car or the car microphone to other apps (`CAPTURE_AUDIO_OUTPUT`, `MODIFY_AUDIO_ROUTING`).
- API 29: the `Presentation` uses `TYPE_PRIVATE_PRESENTATION` set before `show()` (from the API 29 sources); only API 37
  was run. API 31+: the service is started while the attach activity is in the foreground; whether every OEM treats a
  `Theme.NoDisplay` activity as foreground is unknown (a refusal is explained, not a crash).

Simplified or untested:

- Reply audio is converted by linear interpolation without a low-pass filter
  ([details](#reply-audio-in-any-16-bit-format-pcmconverter)).
- A reply interrupted by the car's audio focus loss is tested with both simulated profiles (`ReplyInterruptionTest`),
  not hardware.
- The USB service path (attach activity, service, port) has no instrumented test.
- The identity flow has no Compose screens, only status texts.
- Saved state is fresh per session.
- An IME on the car display is not handled.

## First real-phone test (in order)

1. Debug build, bench wide, compact and real-shaped: picture stats, counter taps, Back/Home/Talk (real-shaped: Talk
   opens once per press with no release), 10 connect/stop cycles, resource counters back at 0.
2. Instrumented suite on the phone, twice: `-e headUnit bench` and `-e headUnit real`. Record which encoder was chosen
   (`OutputMarks.encoder`, hardware?) and its refusals, that `streamVerified` is true (Baseline SPS at the frame size),
   and the timing JSON. An L09 "This phone couldn't make the picture" here is a finding about the phone's encoder.
3. Secure PIN lock and power key during a bench session: `displayPaused`, frames, taps; then screen on.
4. Kill the process mid-session: notification gone, microphone not reopened, next attach starts cleanly.
5. Notifications: the prompt appears only on the Car screen page (turn on, or Connect via USB); deny it: the page
   says notifications are off and offers to turn them on, "Connect via USB" still starts the service, **Stop car
   display** works.
6. Car screen page with stock Android Auto installed and no cable: the page says to plug in, and "Connection help" names
   Android Auto and how to clear its default. "Connect via USB" in there ends as "No car found". With Android Auto set as
   default for a desk unit, "Connection help" and the L01 after a look say the same.
7. With a desk USB head unit: chooser text, Always, L01 (declined), L02 (denied; and unanswered for a minute: "No one
   answered the USB prompt"), L03 (silent). After an L02, "Connect via USB" asks again without a replug. After **Stop
   car display** with the cable still in, the page says to unplug first, and "Connect via USB" under "Connection help"
   ends as "Plug in again". Detach during the permission prompt (no L02, nothing left registered), 10 replugs.

## Parked 2026 Accord wireless check

**Not run.** Turn on App windows first. Stay in Park with the phone unlocked and USB unplugged.

1. Turn on Bluetooth and Wi-Fi, stop any other projection and enable wireless Android Auto on the car if available.
   In **Settings → Car display**, turn the car display on and import an authorized identity under **Certificate**. Tap
   **Connect wirelessly** (**Other wireless options**, then **Another car**, once a car has worked before) and grant the
   requested permissions: precise location up to Android 12L, nearby devices from Android 13.
2. If the car is already paired, select it directly first. If it only offers audio, compare a fresh pairing. This loses
   the saved pairing, so do it only if that is acceptable: forget it on both sides, put the car in Add phone mode and
   tap **Pair a new car** in Autobahn. Confirm the matching codes in Bluetooth settings, check what the car offers
   and return within two minutes. The temporary SDP record is a [compatibility experiment](PROVENANCE.md), not a change
   to the tablet's Bluetooth device class or hands-free profile. The picker reports Android's cached view of the
   **car**, not the reverse. Select the car even if it is under **Other paired devices**, and approve its Wi-Fi if
   prompted.
3. In **Connection details**, note the last stage or error code, not device names, addresses or credentials.
   If the dashboard appears, try a counter tap and Back.
4. Tap **Stop car display**. Check that projection ends and stays off until you select the car again. Retry with
   **Connect to** and the car's name. Also stop during setup, where the button says **Cancel connection**. Stop before
   plugging in for the USB check.
5. Under **Other wireless options**, forget the car: it asks first, and **Connect to** is gone afterwards. Remove the
   certificate and check that connecting, pairing and forgetting are still offered, and that the page asks for a
   certificate.

Then run each of these once, still parked:

- **Refusals and Stop.** Cancel the picker, deny each permission, decline the Wi-Fi. Stop during Bluetooth, the offer,
  the approval, TCP and streaming, from the app and from the notification, and once with notifications denied. After each,
  the phone's own network returns and no prompt, notification, audio or microphone is left after 100 s.
- **Losses.** Drop Bluetooth before and after the phone joins the car's Wi-Fi: only the first may end the attempt. Drop
  Wi-Fi while streaming: at most three reconnects, then "Connection lost", with the microphone closed throughout.
- **Changing over.** Plug in a cable during setup and during streaming: wireless goes on until **Switch to USB** is
  tapped. While USB is connected or asking for permission, no wireless session may start.

The check fails if two sessions ever hold the connection, anything starts late, a resource is left behind, or wireless
starts without a user action.

## First parked-car test (in order)

Turn on App windows first. These are the points where a first real head unit is most likely to fail over USB, in order.
Version 4.1 and the per-format codec are already handled in `:link` (simulated only).

1. **Which app Android hands the car to.** On a stock phone Google's Android Auto declares the same accessory; if it is
   the default ("Always") Autobahn never gets the car (L01; the pre-flight names it before the drive).
2. **Starting the service from the attach activity** while the phone is locked or asleep (Android 12+, OEM rules): a
   refusal shows as an L01 "Android didn't let Autobahn start" instead of a crash.
3. **USB permission** (normally granted by choosing Autobahn in the chooser): L02, or "No one answered" after a minute.
4. **The car starting the protocol** on the opened accessory (projection enabled in the car): L03.
5. **TLS with an authorized projection identity: blocked without one.** No identity: L06; an identity the car does not
   accept: L05. This is the first protocol step that needs a capability an ordinary app cannot make.
6. After the handshake (not reachable without 5): the car may show its own screen first ("Connected. Waiting for your
   car to switch back.", no deadline); the phone's hardware encoder must give a Baseline stream at 1920x1080 that the
   car decodes (L09 when the phone's stream is refused before sending; L10 when the car never acknowledges); touch, keys
   (Talk as a press only is handled), microphone (acknowledged under the car's session number) and reply audio.

Steps:

1. Stock settings, Android Auto installed: open the Car screen page first and record the pre-flight (Connection details,
   Checks); plug in; record which app opens, every prompt, the code shown.
2. Choose Autobahn (Always): record the explanation code and marks; with no authorized identity expect L06 or L05.
3. With an authorized identity: does a picture appear, after the car's own screen if it starts there? Car page, the
   car's row, **Picture and touch**, **Check the four corners**: is the white frame whole, and what does the check say? A
   car without a touchscreen shows only the frame. Then counter taps; Back; Home (the 2023
   Accord has none, use the rail); Talk (a press with no release must act once; a second press two seconds later acts
   again).
4. Reply audio and microphone, including Talk during a reply; Stop releases both.
5. Stop from notification and app; unplug during startup and during the USB prompt; 10 replugs.
6. PIN-locked phone in a pocket, screen off, during projection.
7. Reboot, unlock, plug in.
8. Ten reconnects per phone, car and transport, one of them after a reboot.
9. Timing, once the steps above pass: 30 cold (fresh process) and 30 warm sessions per configuration. Measure from the
   version request to the later of the first acknowledged picture and input bound, then check a counter tap. The targets
   for p95 are under 3 s cold and 1.5 s warm. Report failures apart from the median and p95. `ATTACH` is when the app saw
   the cable, not when it was plugged in, and an acknowledgement proves neither a decoded picture nor a working touch.

For every run record the build, Android version, phone and car model, receiver firmware, prompts, transport, stage or
code, and times. Leave out identifiers, credentials, audio and screenshots. Without an authorized identity stop at the
first blocker: L06 when none is set up, L05 when the car rejects it. Repeat with a second phone family and a second car.

## Checks for connection changes

```sh
./gradlew --offline \
  :link:test --tests '*AcquisitionTest' --tests '*LinkMachineTest' --tests '*LinkTimelineTest' --tests '*WirelessSetupTest' \
  :headunit-sim:test --tests '*AudioFocusStateTest' --tests '*SessionTimelineTest' --tests '*ReconnectCyclesTest' --tests '*ReconnectAfterDropTest' --tests '*RecoveryTest' --tests '*MicrophoneSessionTest' \
  :car:testDebugUnitTest --tests '*Wireless*Test' --tests '*CarWifiTest' --tests '*usb.*Test' --tests '*ProjectionAdmissionTest' --tests '*HostLinkCyclesTest' --tests '*CarScreenWaitTest' --tests '*SurfaceLifecycleTest' --tests '*TeardownTest' --tests '*AttachThrottleTest' --tests '*ReplyInterruptionTest' \
  :app:testDebugUnitTest --tests '*CarConnectionModelTest' --tests '*WirelessConnectionTest' --tests '*CarScreenTest' --tests '*ResourceNamesTest'
```
