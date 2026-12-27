<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Architecture

How the modules fit together. [DECISIONS.md](../DECISIONS.md#architecture) explains why the boundaries are where they are,
the module READMEs cover the implementation, and [STATUS.md](../STATUS.md) lists what's been tested.

## Modules and dependencies

Each edge is a `project(...)` dependency in a build file. Dashed edges are for debug builds, tests or instrumented tests
only.

```mermaid
graph TD
    app[":app"] --> core[":core"]
    app --> vehicle[":vehicle"]
    app --> link[":link"]
    app --> car[":car"]
    app --> assistantAndroid[":assistant-android"]
    app --> windows[":windows"]
    app -.->|debug builds and instrumented tests| sim[":headunit-sim"]
    car --> link
    car -.->|debug bench and instrumented tests| sim
    sim --> link
    sim -.->|tests only| core
    assistant[":assistant"] --> core
    assistant --> vehicle
    assistantAndroid --> assistant
    probe[":probe"]
    labs[":labs"]
```

- `:core`, `:vehicle`, `:link` and `:assistant` are plain Kotlin/JVM. Android classes aren't on their classpath, so
  importing one is a compile error. `:headunit-sim` is Kotlin/JVM too.
- `:core` and `:vehicle` don't depend on each other. `:car` never depends on `:app`, `:core`, `:vehicle` or
  `:assistant`; `:assistant-android` never on `:app`, `:car`, `:link` or `:labs`; `:windows` on none of them.
- Where modules have to meet, the one that can see both writes a small adapter. Only `:app` sees all of them, so most of
  the glue lives there:
  - `carlink/` feeds the car link into the driving monitor and per-car preferences.
  - `talk/` implements the assistant's ports. Its `AppWindowsHosting` tells both the assistant and the edit pipeline
    whether App windows can run apps.
  - `panes/` connects `:core`'s pane runtime to `:windows`' pane view and its interaction gate.
  - `guest/` and `banners/` handle the temporary window and notifications (see [app/README.md](../app/README.md)).
  - `drive/` turns `:vehicle`'s decision into `:core`'s driving check.
  - `profiles/` exports and imports backups.
  - `extensions/` holds `Extensions.ALL`, which is folded into the tile, renderer, signal and tool registries (see
    [EXTENDING.md](EXTENDING.md)).
- `:probe` and `:labs` have no project dependencies; `:labs` talks to `:probe` over IPC at run time. They're experiment
  tools and don't ship in the product APK.
- `:app` uses `:car`, `:assistant-android` and `:windows`. The assistant starts off. App windows is required, so Home
  waits until the companion is running. Connecting to a real car needs a projection identity, either imported or created
  on the phone; a self-made one only works with receivers that accept it.

## Ownership rule

Each feature lives in one module, and the others go through that module's API.

| Feature | Owner | Others use it through |
| --- | --- | --- |
| Screen document, layout solver, fit validation, per-app quirks, tiles, pane runtime, stores, import | `:core` | `ScreenEditor`, `HeadlessDashboard`, `TileRegistry` |
| Signals and freshness, the Park rule, per-car gear delivery, capabilities, expressions, automations | `:vehicle` | `DrivingMonitor.capabilityAnswer`, `SignalRegistry` |
| Car-link wire protocol, identity validation, session, diagnosis codes, startup timeline | `:link` | `CarSession`, `LinkController`, `IdentityImporter` |
| The simulated receiver and the throwaway test identities | `:headunit-sim` | `SimulatedHeadUnit`, the TCP runner |
| Identity vault, USB accessory, H.264 output, car input and audio, foreground service | `:car` | `CarProjection` |
| Conversation, tool registry, deterministic gate, selection, memory, benchmark | `:assistant` | `AssistantSession`, `ToolRegistry`, ports |
| Android implementations of the assistant's ports, credential vault, Talk and settings UI | `:assistant-android` | `AssistantAndroid.create` |
| The App windows companion, its protocol and the pane view | `:windows` | `WindowHost`, `AppPane` |
| Home, the one dashboard renderer, native settings, the glue above | `:app` | (the application) |

The phone, the car picture and the Preview page share one dashboard renderer, `DashboardSurface`. All rectangles come from
`:core`'s `LayoutSolver`: the renderer draws what it returns, and hit-testing reads the same solver. A pane that runs an
app is `:windows`' `AppPane`. The phone's window and the car's `Presentation` can both host it, one at a time.

## The edit path

The phone and each car have their own current layout and `ScreenEditor`. `:core`'s `DisplayScreens` keeps what they share.
If a display's collectors fail, or a car's layout can't be opened or kept, the failure is reported and the other display
and the intent loop carry on (`launchKept`, `collectKept`).

Touch, voice, automations and imports all change a screen the same way: they submit an `EditRequest` to that display's
`ScreenEditor.submit`. The stages run in this order, and the first failure returns a typed rejection:

1. **Request**: plan the operation on the live document. This fails for an unknown pane or when there's nothing to undo.
   If the base revision is stale, the failure is reported as a revision problem.
2. **Capability**: every pane or rail shortcut the edit adds must be supported and registered. App panes are accepted only
   while App windows is available. A layout brought back whole (a switch, Undo, a backup) keeps the window of an app that
   can't run here, and the window says why.
3. **Driving**: ask a `DrivingCheck` about this kind of edit. `:app`'s always allows it (see
   [below](#what-the-driving-decision-is-used-for)).
4. **Fit**: the result must fit the display the layout is for, unless it already didn't.
5. **Revision**: the request's base revision must equal the live revision. Edits are never merged.
6. **Execution**: one store transaction, or only the live screen for a temporary change.
7. **Observed outcome**: the host reports what happened to each affected pane. The result is `AllAppeared`, or
   `PaneFailed` with Retry and Restore. A completed request id never executes twice.

Save, Undo (20 steps), Reset, named screens and delete (which needs confirmation) use the same path. The editor publishes
the live and saved screens as flows, once per accepted edit, and both the phone and the car follow them.

## The car session

`:link` runs the protocol and `:car` supplies the Android side. In tests and in the debug bench, the simulator stands in for
the car. The marks below are `LinkTimeline` marks, which hold only names and milliseconds.

| Step | What happens | Mark |
| ---- | --- | --- |
| 1 | Cable attached (the attach activity starts the service), or the user taps **Connect via USB** | `ATTACH` |
| 2 | USB permission if needed, then `openAccessory` becomes a `StreamTransport` | `USB_HANDOFF` |
| 3 | The head unit sends its version request; the phone echoes the version | `VERSION_REQUEST` |
| 4 | TLS 1.2 inside protocol messages with the user's identity; authentication result | `SECURE_CHANNEL_UP` |
| 5 | Service discovery (the car's identity arrives here), then channel opens: display, input, audio, microphone, sensors | `NEGOTIATION_DONE` |
| 6 | Key binding and display setup, video focus granted | `INPUT_BOUND`, `DISPLAY_READY` |
| 7 | `VideoReady`: `:car` builds encoder, private display and presentation (serial by default); the app's composable, the same dashboard, is drawn into it | `ENCODER_READY` |
| 8 | Frames are sent within the car's acknowledgement window | `FIRST_FRAME_SENT`, `CODEC_CONFIG_ACKNOWLEDGED`, `FIRST_FRAME_ACKNOWLEDGED` |
| 9 | A car touch is mapped to UI pixels and dispatched into the app's own views; a knob moves the focus in them | `FIRST_WORKING_TAP` |
| 10 | The first app content is live (reserved for hosted apps) | `FIRST_LIVE_APP` |
| end | Stop, detach or failure tears down in a fixed order: startup, input, microphone, reply audio, video pump, presentation, display, encoder, wake lock, identity. The surface lifecycle then publishes `RELEASED` once | diagnosis code L01 to L16 if it ended badly |

While a session runs, `:car` publishes:

- the head unit's sensor batches;
- what happened to each sensor on the sensor channel: started, or unavailable with a typed reason;
- link liveness: every message heard, with a 0.5 s keepalive;
- car-data liveness: sensor-channel traffic only.

`:car`'s session reader stamps every message with its receipt time on `SystemClock.elapsedRealtime()`. `:app`'s `carlink/`
passes all of it, with those receipt times, to the device's driving monitor. The monitor, the signal store and the
automation engine share one `elapsedRealtime` clock.

Sensor batches enter as trusted head-unit readings. A closed, refused or unanswered sensor channel, or a failed gear start,
counts as a loss. A failed movement sensor is declared unavailable, and `:vehicle` ends a held Park when the last one goes.
Link up, down and "released" move the monitor's link state. Each session gets an id that's unique across attaches and
process restarts.

The head unit is **not authenticated** (`PeerCertificatePolicy.ACCEPT_ANY`). Its readings are only as trustworthy as the
cable or the wireless device you chose.

Wireless replaces steps 1 and 2 with Bluetooth and Wi-Fi setup
([car/README.md](../car/README.md#startup-sequence-and-timeline-marks)).

Steps 3 to 9 have only run against the simulated head unit over an in-memory link: all of them on an emulator, and sending
the picture (7 and 8) also on one retail tablet. USB, wireless and a real car are untested.

## App windows

[App windows is required](../DECISIONS.md#app-windows) on [both displays](../app/README.md#app-windows-comes-first). Once
connected, the app talks over two small AIDL interfaces to the **companion**, a process started from Autobahn's own APK
that runs as the shell user.

The companion makes one trusted virtual display per pane, starts the app on it, renders into the pane's `Surface`, forwards
touch and keeps the keyboard in the pane. To limit what it can be used for, it:

- serves only the Autobahn app's uid;
- opens only what its target policy allows: launcher or named exported activities, minus a deny list of system surfaces;
- evicts other apps' tasks from its displays;
- exits when the app is updated.

A pane goes from `Requested` to `Attached`, `FrameSeen`, `AppConfirmed` and `Interactive`, and through `Settling` after each
change of size. Each stage has a deadline. The first one missed in a generation triggers the pane's one automatic retry; after
that it ends in a typed failure. Every event carries a pane id and generation, and the app drops events from any other
generation.

## What the driving decision is used for

`:vehicle` works out one decision: `VerifiedPark`, `OffTrip`, `Driving` or `Unknown`. **It doesn't restrict anything you ask
for** ([driving policy](../DECISIONS.md#driving-state)). `CapabilityPolicy.permits` answers yes in every state, so edits,
app input, typing, assistant tools and opening a car's own layout never wait for Park. App search and drag-to-place in the
launcher still do; that [conflict](../DECISIONS.md#14-launcher) is open.

The decision is used for:

- **Display** (`:app`): the vehicle tile, the Car display page and Home's status text.
- **Automations** (`:vehicle`): the "parked" and "started driving" triggers, and stored actions approved as
  `VERIFIED_PARK_ONLY`, which the engine rechecks right before acting. `automation_propose` no longer creates those.
- **Gear hold** (`:vehicle`): when an old Park report still counts. See
  [vehicle/README.md](../vehicle/README.md#what-is-held-and-what-is-not).

`EditGate`, `InteractionPolicy`, `AppInteractionGate` and the `DrivingCheck` adapter are still on these paths and always
allow; removing them is a separate cleanup. The other gates still apply: device capability and fit in `:core`, per-app
grants and confirmations in `:assistant`, and the target policy in `:windows`.

## What is debug-only

- `:headunit-sim` is `debugImplementation` in `:app` and `:car`, and a test dependency elsewhere, so it's never in a release
  build. That also keeps out the throwaway test identity generator (`ThrowawayIdentity`, `@TestingOnly`). `:link`'s tests
  keep a copy of it under `src/test`, and a `:headunit-sim` test fails if the two differ. The production generator is
  `:link`'s `SelfMadeIdentity`, which makes the user's own certificate with one fixed subject.
- `:app` `src/debug` has the debug Application subclass and the Developer tools page: simulated drive, forced display size,
  the simulated head unit, and a switch that lets simulated sessions run automations for real (they're dry runs by default).
  Release builds have no implementation of these; listing the release classes shows no `developer`, bench or `headunit`
  class.
- `:car` `src/debug` has the in-process bench (`CarBenchActivity`, `CarBench`), with an optional loopback TCP mode.
  `car/README.md` records a check that the release AAR contains no bench or simulator class.
- `:assistant`'s fakes, test rig and benchmark runner are test fixtures (`src/testFixtures`), used by its own tests and
  `:assistant-android`'s. Release builds don't contain them.
- `:probe` and `:labs` don't ship in the product APK.
