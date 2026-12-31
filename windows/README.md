<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:windows`: App windows mode

`:windows` runs other installed apps (a clock, a map, a music app) live in Autobahn's panes, side by side, much like
scrcpy's virtual-display mode. Android won't let an ordinary app put another app's window on a display it created
([`docs/COMPATIBILITY.md`](../docs/COMPATIBILITY.md)), so a small **companion** from Autobahn's own APK does it as the adb
shell user. You start it on the phone through Shizuku, or from a computer. The app's pages call it "the helper".

[Autobahn requires it](../DECISIONS.md#app-windows): until the mode is `On`, `:app` shows the turn-on page instead of Home
([rules](../app/README.md#app-windows-comes-first)). The companion works only on Autobahn's own panes; it isn't a general
remote-control tool. [TESTED.md](../docs/TESTED.md) lists what has been tested, and where.

## Where to look

Start with `WindowHost` and `PaneSession` in the [main package](src/main/kotlin/dev/quantumbagel/autobahn/windows/).

- `ui/` and `shizuku/` handle setup and the on-device start route.
- `pane/` hosts the app view, tracks its lifecycle and decides when it can accept input. `lane/` serializes work.
- [src/main/aidl/](src/main/aidl/) defines the Binder interfaces between app and companion. `wire/` holds shared definitions.
- `companion/` is the other process: `CompanionMain`, the server, caller and target checks, the rule for the phone's lock
  (`LockRule`), and the platform calls. `companion/Platform.kt` is the only file with reflection on platform internals.

[Local tests](src/test/) check caller, target and secure-window rules. [Device tests](src/androidTest/) need different
companion states; see [tools/check.sh](../tools/check.sh) for the order.

## Turning it on

Both routes start the **same launcher** (`CompanionMain` without arguments) as the shell user. The first start is always
yours: tap **Turn on** or run the command.

### On the phone, with Shizuku

1. Install [Shizuku](https://shizuku.rikka.app) and start it with wireless debugging or adb, not as root.
2. Open Autobahn's App windows page, tap **Allow**, and accept Shizuku's dialog.
3. If you were allowed there before, tap **Turn on**. After **Allow** it starts by itself.

Shizuku (client `dev.rikka.shizuku:api` and `:provider` 13.1.5, MIT) runs code for apps you've allowed, using its own
identity: the shell user when it was started with wireless debugging or adb, root on a rooted phone. `ShizukuController` turns
that into one state and one action at a time (`ShizukuState`); a Shizuku that runs as root, or as anything but the shell user, is
refused before the permission is asked for.

When you tap Turn on, Autobahn checks Shizuku again and binds a **UserService** (`companion/HelperStarterService`). It calls
`start` once and removes the service. Before it runs anything, `start` checks (`StarterRules`) that:

- the caller has the app's uid;
- it's running as the shell user, which refuses a rooted Shizuku a second time;
- the path is an installed APK's, with no quote, `:` or control character;
- the path **is the APK the service itself was loaded from**, so no caller can make the shell user run another file.

It then runs `CLASSPATH=<apk> app_process / CompanionMain` without a shell, returns its lines and exit status within 30 s, and
ends its own process. The companion is detached (`setsid`) and keeps running. If the launcher fails, or the mode doesn't change
within 20 s, the page says so, with the lines under Details.

**Starting again.** Once somebody has turned App windows on, `:app`'s `WindowTurnOn` starts it without a tap when the setup page is
in front and Shizuku is ready. It first gives a companion that outlived Autobahn's process 3 s to connect, because a second one
would end it. Turn off clears that choice. After one automatic start the next needs a tap, or a companion that stayed connected
for a minute. A window on the car display has no Turn on; it says to start App windows on the phone.

The manifest adds Shizuku's `rikka.shizuku.ShizukuProvider` (exported, but guarded by `INTERACT_ACROSS_USERS_FULL`, which ordinary
apps can't hold), a `<queries>` entry for Shizuku, and its permission `moe.shizuku.manager.permission.API_V23`. Shizuku's library
also looks for Sui, a root implementation of the same API, when the app's process starts. One found that way counts as root and is
refused.

### From a computer

```sh
adb shell CLASSPATH=<Autobahn's installed APK> app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
```

On the App windows page, tap **Use a computer instead** to get this command with the real path filled in. It starts the companion
as a background process (`autobahn-appwin`), prints what happened and returns. You can then unplug the cable.

The companion runs until the phone restarts, you tap **Turn off**, or you run `adb shell pkill autobahn-appwin`. Nothing installs it
or starts it at boot. Running the command again replaces a running companion.

An Autobahn update changes the APK path, so you need the new command. The companion checks every second that the installed app is
still the APK it was started from (same path, uid and signer) and ends itself when it isn't.

## Who it serves

- At start it reads the APK it was loaded from, finds the installed package with exactly that path, and records the package's uid
  and signing-certificate digests. It rechecks them, then connects by calling the app's provider `<package>.windows.companion`.
  `INJECT_EVENTS` guards the provider, so ordinary apps can't reach it.
- On every call, `Binder.getCallingUid()` must be the app's uid. Any other call isn't executed: it gets a `SecurityException`, and
  is logged and counted.
- It acts only on panes Autobahn created (pane id and generation), has no command passthrough and grants nothing. The one setting it
  can change is described at `reconnectAccessibility` below. If the app's process ends, it releases every pane and waits for the app.
- **Only the device's main user (user 0) works.** An Autobahn in a work profile or a secondary user is refused.
- **Its log names packages, never activities** (tag `AutobahnWindows`), and never links or search words. The diagnostic capture (tag
  `AutobahnWindowsDiag`) reduces every window name to a package or a kind. Apps holding `READ_LOGS` can read the log, and it appears
  in bug reports.
- Touch coordinates must be finite numbers; any other value is refused.

## What the companion opens

The caller check covers _who_ is asking. The companion also decides _what_ it opens (`companion/TargetPolicy.kt`), so a compromised
Autobahn process can't widen it:

- **Only launcher entries or a named exported activity of the requested package**, enabled, and not protected by a permission
  Autobahn itself lacks (never judged by the shell's permissions).
- **Sensitive system surfaces are denied** (`DENIED_SURFACE`). The companion builds the list on the device when it starts, and logs it:
  the system packages that handle Settings, app info, permissions, install, uninstall, autofill, credentials, device admin and
  provisioning; the device-policy role holder; the framework's system UI and credential selector; a fixed fallback with the AOSP and
  Google names; and Autobahn itself. It isn't a setting, and the app can't widen it
  ([target policy](../DECISIONS.md#5-target-policy)).
- **Input goes only into its own displays, never into a denied surface.** If the hosted app opens one on its display (Clock's button
  into Settings), the companion refuses touches, focus and moves there. Back still works, so you can leave it.
- **No other app's task stays on a pane display.** The displays have to be public (see below), so any app can launch onto one. A task
  no pane intends is removed at the next poll (every 100 to 250 ms), at most three tries, and reported. The hosted app's own task is
  never touched.

A refused open ends the pane in `Failed` before a display or task is made. The tests are `TargetPolicyTest` (JVM) and
`T_TargetPolicyTest` (through the real companion).

## The interface (`IWindowsCompanion.aidl`), call by call

| Call | What it does | What it relies on (held by the shell user) |
| --- | --- | --- |
| `info` | version, protocol, uid, pid, API level, capabilities | none |
| `openPane` | trusted virtual display rendering into the app's `Surface`; keyboard policy local; starts the launcher activity or named component | `ADD_TRUSTED_DISPLAY`; `IWindowManager.setDisplayImePolicy` (`INTERNAL_SYSTEM_WINDOW`); `startActivityAsUserWithFeature` + `setLaunchDisplayId` |
| `setSurface`, `resize` | new surface, or none (suspended); size and density | display owner |
| `explainPicture` | whether the window on top of a pane that went dark is marked secure; changes nothing | `dumpsys window windows` (`DUMP`) |
| `touch` (one-way), `key`, `back` | one touch event; one edge of a key that moves or presses focus, or Ctrl with L; Back | `InputManager.injectInputEvent` (`INJECT_EVENTS`) |
| `focus` | key focus to the pane's top task | `setFocusedTask` (`MANAGE_ACTIVITY_TASKS`) |
| `openLink`, `search` | a place or a route, or words to look up, to the app the pane was opened for, on its display | as `openPane` |
| `moveTask` | top task of one pane onto another pane's display | `moveRootTaskToDisplay` (`MANAGE_ACTIVITY_TASKS`) |
| `carConnected` | tells of a connected car, or that it's gone, and what the person lets it do behind the phone's lock; see [below](#while-the-phone-is-locked) | `ADD_ALWAYS_UNLOCKED_DISPLAY`; `requestDisplayPower` (`MANAGE_DISPLAYS`); `/dev/uhid`; `ASSOCIATE_INPUT_DEVICE_TO_DISPLAY`; `dumpsys trust`, `display`, `SurfaceFlinger` (`DUMP`) |
| `reconnectAccessibility` | connects Autobahn's own accessibility service again, which Android left half connected after an update: takes its entry out of the list and puts it back, once at most (`ServiceRepair`) | `settings put secure enabled_accessibility_services` (`WRITE_SECURE_SETTINGS`); `dumpsys accessibility` |
| `closePane` | removes the pane's tasks, then its display | `removeTask`; `DESTROY_CONTENT_ON_REMOVAL` |
| `liveCounts` | displays, panes, tasks, refused calls, gesture counts | `getAllRootTaskInfos` (`MANAGE_ACTIVITY_TASKS`) |
| `exit` | releases everything and ends the process | none |

`WindowHost.tap`, `hold`, `enter` and `addressBar` do for Autobahn itself (assisted control) what a finger and a keyboard do, with
the same calls. They refuse while the window takes no touches or shows something protected.

`openLink` takes only `geo:`, `google.navigation:`, `waze:`, `om:` and `osmand.api:` links, and Google Maps' address for a route with
stops, of at most 2,000 characters (`RequestRules.checkLink`). `search` takes one line of at most 200 characters, and the companion
builds the `ACTION_SEARCH` intent itself. Both go only to an exported activity the target policy allows. That an app takes a search
doesn't mean that it shows something for it, so whoever asks has to look. `key` accepts nothing that types.

**Display flags:** `PUBLIC | OWN_CONTENT_ONLY | TRUSTED | SUPPORTS_TOUCH | DESTROY_CONTENT_ON_REMOVAL |
TOUCH_FEEDBACK_DISABLED | OWN_FOCUS`. Panes made with these stop behind the lock screen and with the phone's screen
([comparison](../docs/evidence/windows/emulator-api37-20261219-hardening/README.md)). `PUBLIC` is there for the keyboard: the input
method's window can't go on a private display, so a text field would get focus and no keyboard. That's why the companion evicts
foreign tasks instead.

**`dumpsys input`** tells whether a window takes touches yet. It's read only while a pane waits for a new top activity or settles, at
most once per 100 ms, never on a binder thread or an input lane, and given up after 2 s, because each run holds the input
dispatcher's lock while it prints. The text comes from the `input` service itself (about 6 ms on a Galaxy Tab S11; starting the
program takes about 120 ms), with the program as fallback. The text differs between Android versions. When no line of the pane's
display can be read, the answer is **unknown** and a simpler rule applies: intended app on top and visible, a frame seen. To see what
the parser sees, run `adb logcat -s AutobahnWindowsDiag:I`.

**Handshake.** The app reports the mode as `On` only after the companion's `onCompanionReady`, sent once it has the event channel and
admits calls. An app refuses a companion of another protocol (`Lost(CompanionOutdated)`): run the new command. Events carry pane id
and generation, and the app drops those of any generation other than the pane's current attempt. On the wire a generation `g` is `2g`,
and `2g + 1` for its one automatic retry.

**Platform differences.** Version-specific calls are looked up once. A missing essential one gives `Unsupported` with the reason, and
one that exists with another signature becomes a typed `PlatformMismatch` instead of a crash.

## Pane states

```mermaid
stateDiagram-v2
    Requested --> Attached
    Attached --> FrameSeen
    FrameSeen --> AppConfirmed
    AppConfirmed --> Interactive
    Interactive --> Settling: resize, a surface of another size, a task moved here
    Settling --> Interactive: the window settled on the new size
    Settling --> Failed: NOT_SETTLED, after one retry
    Interactive --> FrameSeen: the app left
    Interactive --> Suspended: no surface
    Suspended --> Attached: a surface again
```

A frame counts when the pane's own surface isn't one uniform color. The app is confirmed when its activity is on top, the input
dispatcher lists its window as touchable, no starting window covers it, and it's at rest. Before that a tap would be lost silently.
Touch is forwarded only in `Interactive`.

| Stage | Deadline (`PaneDeadlines`) | Failure |
| --- | --- | --- |
| On screen and laid out, but no drawing surface | 5 s | `NO_SURFACE` |
| Requested, but not attached | 5 s | `NOT_ATTACHED` |
| Attached, but no real frame | 8 s | `NO_FRAME` |
| A frame, but the app never confirmed on top | 10 s | `NOT_CONFIRMED` |
| Settling | 5 s | `NOT_SETTLED` |

The first missed deadline of a generation triggers **one** automatic retry; the second ends in `Failed`. After the app was confirmed
once, a retry only sends the surface again and never restarts the app.

**`AppLeft` says covered or gone.** Check `PaneEvent.AppLeft.reason` before you reopen an app. Only `CLOSED` means nothing of it is
left. With `COVERED` or `DENIED_SURFACE` the task is still there, Back returns to it, and starting a new generation would restart it.

**The interaction gate fails closed and is live.** Every touch, Back and focus request is **denied until you allow it**. Use
`AppPane(interactionAllowedProvider = { … })`: it's asked at every forwarded event, and once a frame during a gesture. If it throws,
the answer is "deny". When it turns false mid-gesture, the app gets `ACTION_CANCEL` at once.

**Declined input is reported** as `PaneNotice.InputDeclined`, at most once a second per pane, with a count of the others. Reasons:
`INTERACTION_GATE`, `NOT_INTERACTIVE`, `APP_LEFT`, `DENIED_SURFACE`, `SETTLING`, `NO_TARGET` (no window took the touch) and `BACKLOG`
(the queue was full, or the touch over 300 ms old). `PaneNotice.FirstTouch` says why a first tap may not have landed.

### Input delivery

- A touch-down during a resize is **declined, never held**. All panes' touches arrive on one binder node, so holding one would delay
  every other pane's, and they would go in later with old timestamps.
- Each pane has **one ordered lane** on both sides (`SerialLane`), so a touch never overtakes the resize before it, and one pane's slow
  call never delays another. Both queues hold 64 events; an overflow drops the whole gesture.
- A gesture is delivered **whole or not at all** (`PaneInput`). One that can't finish ends with a confirmed `ACTION_CANCEL`.
- `delivered + declined + abandoned + inFlight == forwarded` always holds (`WindowHost.inputCounts`).
- Each pane counts its own fingers (`PaneFingers`), because Compose hands every embedded view the whole event.
- **A key of the keyboard in a pane is touched through Autobahn's window,** which takes the focus with it. On Android 13 and 14 that closed the keyboard
  after every letter, also with a focus of the pane's own (`OWN_FOCUS`, from 14 on). 17 doesn't mind. So, before 17, `OneFocus` keeps Autobahn's window out of it while an app has the focus.
  The activity that shows panes has to pass its touches through `OneFocus.touch`.
- After a task move, input can still list the app on the old display. Only when `dumpsys input` shows that, about 200 ms later, the
  companion resizes the display by 1 px and back. Those are two size changes, and an app that doesn't handle them is recreated twice.

### Keeping a pane

- **A recreated activity keeps its panes.** The pane is suspended, and the new view takes it back when it binds the same pane id and
  generation within 5 s. The app isn't started again.
- **A pane the host still has a place for is kept** for 10 min if `AppPane(keepWhenReleased = { … })` says so. `WindowHost.keepOnly` and
  `releaseKept` let go. Autobahn keeps apps this way while Settings is open and when the car display goes away, and lets them go when
  memory is short (`panes/KeptApps.kt` in `:app`).
- **Two views, one pane id** (the phone's window and the car's `Presentation`): a newer generation replaces the older one. The same
  generation is a **handover**: the app's display gets the new view's surface, and the app keeps its state. The other view says "Showing
  on another display", and gets the pane back when the newer one lets go. An older generation is ignored. `AppPaneView.claim()` takes a
  pane back.
- When Autobahn's process ends, the companion releases every display and removes the panes' tasks.

A `SurfaceView` inside a Compose `AndroidView` can get its size after the pre-draw in which it creates its surface. On a still screen no
further frame comes, so the view asks for one.

### An app that may not be shown

An app can mark a window secure (`FLAG_SECURE`: banking, private tabs, some players), and Android draws black in its place. This module
can't show those windows; it only detects them. The companion looks once for the window's flag before a pane counts as ready, and again
when the pane's picture is one plain dark color (32 by 32 pixels, every 3 s). An app that is secure from the start fails with `PROTECTED`.
One that shows a secure screen later keeps running, and the pane says "This app can't be shown in a window". A player that protects only
its video surface isn't detected.

## Using it from the app

```kotlin
val host = WindowHost.get(context)              // one per process
host.mode                                       // StateFlow<ModeState>: Off, Connecting, On(version, caps), Lost(reason), Unsupported(reason)
host.stopCompanion()                            // Turn off

AppPane(paneId = 1, generation = 1, target = PaneTarget("com.android.deskclock"),
    onOpenGuide = { /* show TurnOnAppWindowsPage */ }, modifier = Modifier.size(480.dp),
    interactionAllowedProvider = { policy.allowsAppInput() },   // asked per event; default: denied
    controller = rememberAppPaneController(), onEvent = { e -> /* PaneEvent */ }, onNotice = { n -> /* PaneNotice */ },
    look = PaneLook(/* colours, px */), cover = PaneCover("Couldn't start this app", action = "Try again"),
    onCoverAction = { /* bump the generation */ })
TurnOnAppWindowsPage(host.guide, host.mode, onTurnOff = host::stopCompanion)
```

`AppPaneView` is the same pane as a `View`, for an `Activity` or a `Presentation` on a `VirtualDisplay` Autobahn owns. A touch
dispatched to the presentation reaches the app. `WindowHost.displayOf(paneId, generation)` tells which display an app runs on; the
assistant uses it to read and operate an app in its window. Add `<queries>` to your manifest for the apps you show.

When its app isn't on screen, a pane shows the app's icon and name, one line and up to two buttons (`PaneSays`). An app that only comes
back has no line for the first 5 s. While the phone is locked and for 0.7 s after, no frame counts and no deadline ends the wait.
`PaneCover` replaces the pane's own words, and takes every touch on it.

**Covering a resize.** `AppPaneController.prepareResize` copies the pane's own surface in memory, and `ResizeCover` shows it until the app
has drawn at the new size (`CoverRules`, at most 1.8 s). The pane takes no new touches meanwhile: a touch just before the size change
moves Android's focus, and Android 17 then waited 2 s for it to time out (seen on a Galaxy Tab S11). Nothing of the picture goes to disk
or diagnostics.

### While the phone is locked

Apps in panes neither draw nor take touches then. That follows from the display flags above. Autobahn (`panes/PhoneLock.kt` in `:app`)
shows "Unlock your phone" in the car display's windows meanwhile, and doesn't count an app that only went out of sight as closed. When you
unlock the phone, it retries the panes that failed meanwhile, and after 3 s those whose app hasn't come back.

**The companion can also let a car's apps go on.** Autobahn doesn't offer that, because it can leave the phone behind a lock screen that no
swipe opens (below). `WindowHost.carConnected(display, may)` names the app's own display that is the car's picture and what the person lets
it do (`CarMay`); null ends it at once. It's about panes composed with `AppPane(onCar = true)`. `LockRule` decides, once a second and when the
phone locks or opens. `WindowHost.lockWord` has the answer:

| `WhileLocked` | When |
| --- | --- |
| `OFF` | No car, or one whose apps stop with the lock |
| `UNSUPPORTED` | Android before 15, or one that made no such display in a trial when the companion started |
| `NO_CAR` | `dumpsys display` has no virtual display of that name, of this package and uid |
| `UNLOCK_FIRST` | There is a `LockBar` (Lockdown and the like, another user, or an Android that doesn't say), or was since the phone was last open; or the car needs an unlock first and the phone wasn't open since, or the display was gone for over a minute |
| `ON` | Otherwise |

Autobahn closes the whole car with Lockdown or another user, also one whose apps were to stop anyway. The [reasons](../DECISIONS.md#4-locked-phones)
and [what it protects against](../docs/PRIVACY_AND_SECURITY.md#apps-in-the-car-while-your-phone-is-locked) are elsewhere. What was learned:

- **Two kinds of display.** A display stays what it was made as, so the companion makes one of the other kind (`ALWAYS_UNLOCKED`,
  `OWN_DISPLAY_GROUP`), moves the pane's tasks there, gives it the surface and releases the old one. The app keeps its state.
- **The surface goes over only once the old display draws nowhere** (`Platform.awaitUndrawn`). Handed over earlier, the pane now and then
  stayed black for good. Never test a surface with a producer of your own: that hung the compositor, and with it Android, for a minute.
- **The phone's screen goes off.** Android 17 has every public virtual display share the phone's power and lays a black layer over each. A
  display made while the phone sleeps stays on after `requestDisplayPower`, and has no such layer if it gets its surface only after Android
  switched it off once (`Platform.stayOn`).
- **Touches while the screen is off.** Android drops injected touches for a sleeping display, but not those of an input device that belongs
  to one that is on. `PaneTouchscreen` is such a device, through `/dev/uhid`. It doesn't wake the phone.
- **The keyboard** must be sure to open in the pane. Without the local keyboard policy the pane stays behind the lock.
- **No ordinary display is made behind the lock** (`CompanionServer.hold`), because Android puts its lock screen on it.
- **Displays go one at a time** (`DisplayPace`), after 0.15 s without any change to a display. Android 17's SystemUI can miss that a display
  went away if another changes in the same few milliseconds. When the phone locks it then makes a lock screen for the display that is gone,
  and that lands on the phone's own screen and takes every touch. **Restarting the phone cures that**; screen off and on doesn't. It still
  happened for about 1 display in 480 on the emulator. [How it was found and
  measured](../docs/evidence/windows/emulator-api37-20261230-known-cars/README.md#the-lock-screen-that-no-swipe-opened).

## Android versions

Tried on emulators on 2026-12-31 ([run](../docs/evidence/app/emulator-api31-36-20261231/README.md)). Only 17 has run on a real device.

| Android | App windows |
| --- | --- |
| 15 and 16 (API 35, 36) | Work, with everything |
| 14 (API 34) | Works. Without `requestDisplayPower`, apps can't go on behind the phone's lock, which Autobahn doesn't offer anyway |
| 13 (API 33) | Works, without that either, and with one focus for all displays |
| 12 and 12L (API 31, 32) | Don't work, so the APK doesn't install (`minSdk` 33). The shell user may not make trusted displays there |

**Android's compositor can abort,** and the screen restarts with it (`You can't generate a SkSurface for a read-only texture`). Seen once, on 13, in about
900 openings on 13 to 16, and not known from 17.
A pane's display draws into the buffers of a view on the phone, and these versions keep a buffer as one for reading only when the view's side was first to
name it. Autobahn can't prevent that as long as a pane is a `SurfaceView`. From 15 on Android has a repair, `renderable_buffer_usage`,
which was off in every image tried, 17 too; `dumpsys SurfaceFlinger` says so.
After such a restart the companion is of no use any more: start it again.
