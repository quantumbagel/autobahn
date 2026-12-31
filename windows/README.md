<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:windows`: App windows mode

This page describes how App windows is meant to work; [TESTED.md](../docs/TESTED.md) lists what has been tested, and where.

## What it is, and what it is not

`:windows` runs other installed apps (a clock, a map, a music app) live in Autobahn's panes, side by side, much like
scrcpy's virtual-display mode. Android won't let an ordinary app put another app's window on a display it created
([`docs/COMPATIBILITY.md`](../docs/COMPATIBILITY.md)), so a small **companion** from Autobahn's own APK does it as the adb
shell user. You start it on the phone through Shizuku, or from a computer.

[Autobahn requires it](../DECISIONS.md#app-windows): until the mode is `On`, `:app` shows the turn-on page instead of the
first question or Home ([rules](../app/README.md#app-windows-comes-first)). You need USB or wireless debugging, since
Shizuku itself is started with one of them. A Shizuku running as root is refused (see below). The companion works only on
Autobahn's own panes; it isn't a general remote-control tool.

## Where to look

Start with `WindowHost` and `PaneSession` in the [main package](src/main/kotlin/dev/quantumbagel/autobahn/windows/).
The package boundaries follow the two processes:

- `ui/` and `shizuku/` handle setup and the on-device start route.
- `pane/` hosts the app view, tracks its lifecycle and decides when it can accept input. `lane/` serializes work.
- [src/main/aidl/](src/main/aidl/) defines the Binder interfaces between host and companion. `wire/` holds shared
  protocol definitions.
- `companion/` contains `CompanionMain`, the server, caller and target checks, the rule for the phone's lock (`LockRule`), and the
  platform calls for displays and input.

[Local tests](src/test/) check caller, target and secure-window rules. [Device tests](src/androidTest/) exercise
connection, lifecycle, input and compatibility. The required companion state varies by test; see
[tools/check.sh](../tools/check.sh) for the order.

## Turning it on

Both routes start the **same launcher** (`CompanionMain` without arguments) as the shell user. The first
start is always yours: tap **Turn on** or run the command. Nothing in this module starts it without a call to
`ShizukuController.turnOn`; when Autobahn makes that call by itself is described [below](#on-the-phone-with-shizuku).

### On the phone, with Shizuku

1. Install [Shizuku](https://shizuku.rikka.app) and start it with wireless debugging or adb, not as root.
2. Open Autobahn's App windows page, tap **Allow**, and accept Shizuku's dialog.
3. If you were allowed there before, tap **Turn on**. After **Allow** it starts by itself.

Shizuku (client `dev.rikka.shizuku:api` and `:provider` 13.1.5, MIT) runs code for apps you've allowed, using its own
identity: the shell user when it was started with wireless debugging or adb, root on a rooted phone. The App windows page
shows one state and one action at a time (`shizuku/ShizukuState.kt`, `ShizukuController`, a fake-able `ShizukuGateway`; the
real one is `ShizukuClient`):

| State | When | Sentence and action |
| --- | --- | --- |
| `NotInstalled` | no Shizuku binder and package `moe.shizuku.privileged.api` missing | Install Shizuku, then come back. / Get Shizuku |
| `NotRunning` | installed, no live binder | Open Shizuku and start it. / Open Shizuku |
| `TooOld` | `isPreV11()` or server version below 13 (UserService with a `Context` constructor) | Update Shizuku, then come back. / Update Shizuku |
| `RunsAsRoot`, `OtherIdentity` | `getUid()` is 0, or anything but 2000; decided before the permission | start Shizuku with wireless debugging / Open Shizuku |
| `NeedsPermission`, `Denied` | `checkSelfPermission()` not granted; `Denied(canAskAgain = false)` once `shouldShowRequestPermissionRationale()` | Allow (Shizuku's dialog), or Open Shizuku |
| `Ready` | shell user, allowed | Turn on |
| `Starting`, `Started`, `Failed` | after Turn on | progress; `Failed(StartFailure)` / Try again |

When you tap Turn on, Autobahn checks Shizuku again. Only if it's `Ready` does it bind a **UserService**
(`companion/HelperStarterService`, AIDL `wire/IHelperStarter`: `Bundle start(String apkPath) = 1`,
`void destroy() = 16777114`) with `Shizuku.bindUserService` (tag `autobahn-helper-starter`, version = the app's
version code, `daemon(false)`). It calls `start` once off the main thread and unbinds with `remove = true`. Shizuku creates
the service by class name in a separate process.

Before it runs anything, `start` checks (`StarterRules`) that:

- the caller has the app's uid;
- it's running as the shell user, which refuses a rooted Shizuku a second time;
- the path passes the same check as the computer command (`EnableGuide.isInstalledApkPath`: absolute, `.apk`, no quote, `:`
  or control character);
- the path **is the APK the service itself was loaded from** (`applicationInfo.sourceDir`), so no caller can make the shell
  user run another file.

It then runs `EnableGuide.deviceCommand(apk)`, `CLASSPATH=<apk> app_process / CompanionMain`, with a `ProcessBuilder` (no
shell; `LaunchRunner`). It collects the launcher's lines (at most 40, 300 characters each) and exit status within 30 s,
returns them, and ends its own process 3 s later (or at `destroy`). The companion is detached (`setsid`) and keeps running.
It's the same companion as on the computer route, with the same uid check, `CallerGate` and provider handshake.

If the launcher ends with a non-zero status, the state is `Failed(HelperExited(status, lines))` and the lines are under the
page's Details. If it reports success but the mode doesn't change within 20 s, the state is `Failed(NotConnected)`.

The controller listens to Shizuku (binder received and dead, permission results) only while the page, or a window you asked
to turn on, follows it (`attach(who)`, `detach(who)`). It checks again when you come back to the page, and never starts
anything from a listener itself. Get Shizuku and Update Shizuku open the store's page (`market://details`), or shizuku.rikka.app on
a phone without a store. If neither opens, the page shows the address.

**Starting again.** Once somebody has turned App windows on, `:app`'s `WindowTurnOn` calls `turnOn` without a tap when the
setup page is in front and the state is `Ready`. It first gives a companion that outlived Autobahn's process 3 s to connect,
because a second one would end it. Turn off clears the stored choice. After one automatic start the next needs a tap, or a
companion that stayed connected for a minute.

**Turn on in a window.** A host can share one controller between the page and its windows, as Autobahn does
(`panes/WindowTurnOn.kt` in `:app`). If Shizuku is running and allowed, Turn on in a window on the phone starts the helper right
there. Otherwise the App windows page opens. A window on the car display has no Turn on. It says to start App windows on the phone.

The manifest adds:

- Shizuku's `rikka.shizuku.ShizukuProvider` (`${applicationId}.shizuku`), which the Shizuku service uses to hand the app its
  binder. It's exported but guarded by `INTERACT_ACROSS_USERS_FULL`, which ordinary apps can't hold.
- a `<queries>` entry for `moe.shizuku.privileged.api`.
- `uses-permission moe.shizuku.manager.permission.API_V23`, from Shizuku's own library manifest.

`ShizukuProvider.onCreate` also calls `Sui.init` every time the app's process starts (Shizuku's default since 12.1.0). To
find Sui, a root implementation of the same API, Shizuku's library makes one binder transaction to the activity service
through `ServiceManager` by reflection. None of Autobahn's code runs then. A Sui found that way runs as root, so it's
`RunsAsRoot`.

### From a computer

```sh
adb shell CLASSPATH=<Autobahn's installed APK> app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
```

On the App windows page, tap **Use a computer instead** to get this command with the real path filled in (`EnableGuide`,
`applicationInfo.sourceDir`). It starts the companion as a background process of the shell user (`setsid`, process name
`autobahn-appwin`), prints what happened and returns. You can then unplug the cable.

The companion runs until the phone restarts, you tap Autobahn's **Turn off**, or you run `adb shell pkill autobahn-appwin`.
Nothing installs it or starts it at boot. Running the command again replaces a companion
that's already running.

An Autobahn update changes the APK path, so you need the new command. The companion checks every second that the installed
app is still the APK it was started from (same `sourceDir`, uid and signer, `InstallCheck`) and ends itself when it isn't,
even if you don't open the app. If the app starts in the second before that check, it detects the old companion and tells you
to run the new command.

## Who it serves

- At start it reads the APK it was loaded from, finds the installed package with that exact `sourceDir`, and records the
  package's uid and SHA-256 signing-certificate digests. A command naming an older APK is refused.
- It rechecks package, uid, signer and that the provider belongs to that package, then connects by calling the app's
  provider `<package>.windows.companion`. `INJECT_EVENTS` guards the provider, so ordinary apps can't reach it.
- On every call, `Binder.getCallingUid()` must be the app's uid. Any other call isn't executed: it gets a
  `SecurityException`, and is logged and counted (`liveCounts().refusedCalls`).
- It acts only on panes Autobahn created (pane id + generation), has no command passthrough, changes no settings, and grants
  nothing. If the app's process ends, it releases every pane and waits for the app to start again. A late death notice of an
  earlier process is ignored, so it can't drop a newer connection (`DeathNotices`).
- **Only the device's main user (user 0) works.** Starting activities, the provider look-up and the package checks all name
  user 0 (`Platform.USER_OWNER`). An Autobahn installed in a work profile or a secondary user is refused.
- **Its log names packages, never activities** (tag `AutobahnWindows`): which app a pane started and which app is on top, but
  not which of its screens. That includes error texts: a failed start names the package, and the app's first-touch problem
  line names the package of the focused window. Component names travel only in typed event fields (`EV_TOP`, `EV_LAUNCHED`,
  `EV_FIRST_TOUCH`). The diagnostic capture (tag `AutobahnWindowsDiag`, below) reduces every window name to a package or a
  kind. Apps holding `READ_LOGS` can read the log, and it appears in bug reports.
- Touch coordinates must be finite numbers; any other value is refused (`RequestRules.checkCoords`).

## What the companion opens

The caller check covers _who_ is asking. The companion also decides _what_ it opens (the target policy,
`companion/TargetPolicy.kt`), so a compromised Autobahn process can't widen it:

- **Only launcher entries or a named exported activity of the requested package.** If you don't name a class, it opens the
  package's first launcher activity that is exported, enabled and not protected by a permission Autobahn lacks. If you do,
  it must be an activity of that same package, exported and not permission-protected (checked against Autobahn's own
  permissions, never the shell's). Refusals: `NO_LAUNCHER_ACTIVITY`, `NOT_FOUND`, `NOT_EXPORTED`, `PERMISSION_REQUIRED`.
- **Sensitive system surfaces are denied by default** (`DENIED_SURFACE`). The companion builds the list on the device when it
  starts, and logs it:
  - the system packages that handle the Settings, app-info, permission-request, permission-management, install, uninstall,
    autofill-settings, credential-provider-settings, add-device-admin and managed-provisioning intents;
  - the device-policy role holder;
  - the packages the framework's configuration names for system UI and the credential selector
    (`config_systemUIServiceComponent`, `config_credentialManagerDialogComponent`);
  - a fixed fallback with the AOSP and Google names (`android`, `com.android.settings`,
    `com.android.permissioncontroller`, `com.google.android.permissioncontroller`, `com.android.packageinstaller`,
    `com.google.android.packageinstaller`, `com.android.systemui`, `com.android.credentialmanager`,
    `com.android.managedprovisioning`, `com.android.devicelockcontroller`);
  - Autobahn itself.

  The list is a code constant plus what the device reports. It isn't a setting, and the app can't widen it. See
  [target policy](../DECISIONS.md#5-target-policy).
- **Input goes only into its own displays, never into a denied surface.** Touches, Back and key focus go only to displays the
  companion made for this app (by pane id and generation), and a task moves only between two of them. If the hosted app opens
  a denied surface on its display (Clock's button into Settings), the pane reports `AppLeft` as before and the app stops
  forwarding. The companion refuses touch-downs, focus and moves on that display while the denied surface is on top. Back
  still works, so you can leave the surface.
- **No other app's task stays on a pane display.** The displays have to be public (see "Display flags" below), so any app can
  launch onto one. A task whose app no pane intends is removed at the next poll (every 100–250 ms) and reported as
  `FOREIGN_TASK`. If removal fails, it's tried again on the next polls, at most 3 times, then reported as "could not be
  removed" and counted (`LiveCounts.evictionFailures`). Remembered ids are trimmed to tasks that still exist. The hosted
  app's own task is never touched, and a denied surface (which gets no input) is left for you to go Back from, as above.

You get a refusal as `PaneEvent.Error(code = Wire.ERR_REFUSED, refusal = "DENIED_SURFACE" | …)`. A refused open ends the
pane in `Failed(failure = REQUEST_FAILED)` before a display or task is made, and is counted in `LiveCounts.refusedTargets`.
The tests are `TargetPolicyTest` (JVM) and `T_TargetPolicyTest` (through the real companion).

## The interface (`IWindowsCompanion.aidl`), call by call

| Call | What it does | Platform capability it relies on (held by the shell user) |
| --- | --- | --- |
| `info` | version, protocol, uid, pid, API level, capabilities | none |
| `openPane` | trusted virtual display rendering into the app's `Surface`; keyboard policy local; starts the launcher activity or named component | `createVirtualDisplay` with `TRUSTED` (`ADD_TRUSTED_DISPLAY`); `IWindowManager.setDisplayImePolicy` (`INTERNAL_SYSTEM_WINDOW`); `IActivityManager.startActivityAsUserWithFeature` + `ActivityOptions.setLaunchDisplayId` (launch on another display) |
| `setSurface` | new surface, or none (suspended) | `VirtualDisplay.setSurface` (display owner) |
| `explainPicture` | whether the window on top of a pane that went dark is marked secure (`EV_PICTURE`); reads the window list, changes nothing | `dumpsys window windows` (`DUMP`) |
| `resize` | size and density | `VirtualDisplay.resize` (display owner) |
| `touch` (one-way) | one touch event, display pixels, touch actions only | `InputManager.injectInputEvent` + `InputEvent.setDisplayId` (`INJECT_EVENTS`) |
| `focus` | key focus to the pane's top task | `IActivityTaskManager.setFocusedTask` (`MANAGE_ACTIVITY_TASKS`) |
| `back` | Back into the pane | as `touch` |
| `key` | one edge of a key that moves or presses focus: Tab, the directions, their centre, Enter, with or without Shift, and Ctrl with L (protocol 6) | as `touch` |
| `openLink` | a place or a route to the map app the pane was opened for, on the pane's display (protocol 6) | `IActivityTaskManager` start on the display, as `openPane` |
| `moveTask` | top task of one pane onto another pane's display | `IActivityTaskManager.moveRootTaskToDisplay` (`MANAGE_ACTIVITY_TASKS`) |
| `search` | words to look up in the app the pane was opened for, on the pane's display (protocol 9) | as `openLink` |
| `carConnected` | tells of a connected car, or that it is gone, with what the person lets it do behind the phone's lock (`CarMay`, protocol 8); see [below](#while-the-phone-is-locked) | `VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED` (`ADD_ALWAYS_UNLOCKED_DISPLAY`); `IDisplayManager.requestDisplayPower` (`MANAGE_DISPLAYS`); `/dev/uhid`; `IInputManager.addUniqueIdAssociationByPort` (`ASSOCIATE_INPUT_DEVICE_TO_DISPLAY`); `dumpsys trust`, `display`, `SurfaceFlinger` (`DUMP`) |
| `reconnectAccessibility` | connects Autobahn's own accessibility service again, which Android left half connected after an update (protocol 8): takes its entry out of the list and puts it back, once at most (`ServiceRepair`) | `settings put secure enabled_accessibility_services` (`WRITE_SECURE_SETTINGS`); `dumpsys accessibility` |
| `closePane` | removes the pane's tasks, then its display | `IActivityTaskManager.removeTask`; display flag `DESTROY_CONTENT_ON_REMOVAL` |
| `liveCounts` | displays, panes, tasks on them, tasks ever shown that still exist, refused calls, stale requests, events dropped | `getAllRootTaskInfosOnDisplay`, `getAllRootTaskInfos` (`MANAGE_ACTIVITY_TASKS`) |
| `exit` | releases everything and ends the process | none |

`WindowHost.tap`, `hold`, `enter` and `addressBar` press a place, hold it and drag from it, press Enter or Ctrl and L in a window for Autobahn itself (assisted control). They use `touch`, `focus` and `key` like
a finger and a keyboard do, and refuse while the window takes no touches or shows something protected. The app asks its interaction gate first. Ctrl and L open a browser's address bar, also where a page has scrolled it away; the app sends them only to a browser's window.

Since companion 1.4.0, `touch` only queues the event on the pane's input lane and returns. `resize`, and a `setSurface` with
another size, make the pane settle. `focus` is skipped when the pane's display already has focus
(`getFocusedRootTaskInfo`). `liveCounts` also carries per-pane gesture counts, the move relayouts and the `dumpsys` runs
(see "Input delivery").

**Polling and `dumpsys input`.** The companion polls `getAllRootTaskInfosOnDisplay` for the activity on top every 250 ms, or
every 100 ms while a pane waits for its window. To find out whether that window takes touches yet, it reads `dumpsys input`
as the shell user (read only), and only while a pane waits for a new top activity or settles. It runs at most once per 100 ms,
by one caller at a time, from the monitor thread or a diagnostics thread, never from a binder thread or an input lane, and is
given up after 2 s (`DumpsysSource`, `Platform.dumpsysInput`). These bounds matter because each run holds the input
dispatcher's lock while it prints (an inference from AOSP's `InputDispatcher::dump`).

A new size or a task move wakes the monitor at once. For up to a second it then looks again 16 ms after each look, with one
fresh text for all panes that settle. That is affordable because the text comes from the `input` service itself: about 6 ms on
a Galaxy Tab S11, where starting the `dumpsys` program takes about 120. The program is the fallback. A window that doesn't fill
its display counts as at rest once its frame has stayed the same for 100 ms (`PaneReadiness`).

**Connecting** uses `IActivityManager.getContentProviderExternal` (`ACCESS_CONTENT_PROVIDERS_EXTERNALLY`) and
`getRunningAppProcesses`.

**Display flags:** `PUBLIC | OWN_CONTENT_ONLY | TRUSTED | SUPPORTS_TOUCH | DESTROY_CONTENT_ON_REMOVAL |
TOUCH_FEEDBACK_DISABLED | OWN_FOCUS`. Panes made with these stop behind the lock screen and with the phone's screen
([comparison](../docs/evidence/windows/emulator-api37-20261219-hardening/README.md)). `ALWAYS_UNLOCKED` and `OWN_DISPLAY_GROUP` are
added only for a pane in the car's picture, while [that is allowed](#while-the-phone-is-locked).

`PUBLIC` is there for the keyboard. Without it, an unrelated app can't see the pane display or launch onto it, but the
input method's window can't go on a private display either: a text field gets focus and the keyboard never shows. So the
flag stays, and the companion evicts foreign tasks instead (above).

**Events** (`IWindowsHostEvents.aidl`, one-way) carry pane id and generation: attached, launched, top, resized, suspended,
resumed, task moved, error, closed, first touch, input declined (protocol 3), picture (protocol 4); plus "companion exiting",
"companion ready" and what the companion made of `carConnected` (`WhileLocked` and `LockBar`, with the number of the call; protocol 8). "Attached" comes again when a pane changes its display. "Top" also says whether the app's window takes touches yet and why not. The app drops events of any
generation other than the pane's current attempt. On the wire, the app's generation `g` is sent as `2g` (first attempt) and
`2g + 1` (its one automatic retry), so a retry is newer to the companion and `g + 1` is newer than both. The app's API only
ever shows `g`.

**Keys into an app (companion 1.7.0, protocol 6).** `AppPaneView.key` and `AppPaneController.key` send the car's knob
input to the app in a pane, behind the same interaction gate as a touch. `PaneKeys` accepts only keys that move the focus
or press what has it, and Ctrl with L: nothing that types, no other key with Ctrl, and none of Android's own keys. A denied surface on top refuses a press, but its
release always goes through. An app that draws its own controls without Android focus can't be operated with the knob.

**Handshake (protocol 2, now 9: companion 1.10.0).** The app answers the companion's hello, but reports the mode as `On` only
after `onCompanionReady`. The companion sends that once it has the app's event channel and admits its calls (in that order).
If no ready arrives, the app retries `info` (answered only once the companion admits it) for up to 10 s, then shows
`Lost(HandshakeFailed)`. When the app's process ends, the companion closes its gate again, so a new process has to complete
its own handshake. An event with nowhere to go is logged and counted (`liveCounts().eventsDropped`).

**Platform differences.** All version-specific calls are looked up once in `companion/Platform.kt`, the only file with
reflection on platform internals (lint's private-API checks are suppressed there, with the reason). A failed lookup names the
capability and the reason. If an essential one is missing, the app shows `Unsupported` with that text.

A call can also match by name and count but have a different signature on some build (`IllegalArgumentException` from
`invoke`, or a `LinkageError` such as `NoSuchMethodError` from inside the framework). That becomes a typed `PlatformMismatch`
(`ERR_UNSUPPORTED` to the app; `HiddenCalls`). The keyboard policy then reports itself unavailable instead of throwing, a lane
or the monitor logs it and goes on, and closing a pane releases its display even when removing its task throws
(`PaneRelease`).

An app of protocol 3 refuses a protocol 2 companion left running from an older install (`Lost(CompanionOutdated)`): run the
new command. The APK-path check refuses it as well.

## Pane states

`Requested → Attached → FrameSeen → AppConfirmed → Interactive ⇄ Settling`, then `Suspended`, `Failed(reason, failure)`
or `Closed`.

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

A frame counts when the pane's own surface (PixelCopy of Autobahn's `SurfaceView`) isn't one uniform color. The app is
confirmed when the companion reports the intended package's activity on top and visible. Touch is forwarded only in
`Interactive` and while the interaction gate allows it. Another app on top (`AppLeft`) drops the pane back to `FrameSeen`.

**`AppLeft` says covered or gone.** Check `PaneEvent.AppLeft.reason` before you reopen an app:

- `CLOSED`: nothing of the intended app is left on the pane's display (left with Back, finished, replaced). This is the only
  reason to open the app again.
- `COVERED`: another screen is on top of its task.
- `DENIED_SURFACE`: that screen is a denied surface (Settings, a permission dialog).

For the last two the task is still there. Back returns to it, and the pane becomes `Interactive` again by itself in the same
generation. Stock Clock shows why this matters: its notification banner opens Settings' notification page inside the pane. If
you treat that `AppLeft` as a closed app and start a new generation, you restart Clock. The companion never removes a task of
the intended package; eviction only removes other apps' tasks, and never a denied surface.

**Declined input is reported.** Input that doesn't reach the app comes back as `PaneNotice.InputDeclined(paneId,
generation, input, reason, suppressed)`, on `AppPaneView.onNotice`, `AppPane(onNotice = …)` and `WindowHost.notices`.
`input` is `touch`, `back`, `focus` or `move`. `reason` is one of:

- `INTERACTION_GATE`: the caller's gate said no.
- `NOT_INTERACTIVE`: starting, or no surface.
- `APP_LEFT`: the intended app is covered or gone.
- `DENIED_SURFACE`: the companion refused input into a denied surface.
- `SETTLING` (since protocol 3): the pane is `Settling`.
- `NO_TARGET` (since protocol 3): the input dispatcher found no window for the touch-down, or the end of a delivered gesture
  was lost.
- `BACKLOG` (since protocol 3): a pane's input queue was full, or the touch-down was more than 300 ms old when it was about
  to be injected.

Touches outside the app's area (insets) aren't reported. You get at most one notice a second per pane id. Declines in between
are added to the next notice's `suppressed` count, or to a trailing notice once the second has passed, so the notices plus
their `suppressed` count every decline exactly once (`DeclineLimiter`; `WindowHost.inputsDeclined` counts them all).

**The interaction gate fails closed and is live.** Every touch event, Back and key-focus request to the hosted app is
**denied until you allow it**: `AppPaneView.interactionAllowed` is false until set, and `AppPane(interactionAllowed = …)`
defaults to false.

Prefer a live check: `AppPane(interactionAllowedProvider = { policy.permits(monitor.decision.value) })` (or
`AppPaneView.interactionPolicy`). It's asked at the moment of every forwarded event, and once a frame while a gesture is being
forwarded, so a change needs no recomposition. If you set it, it alone decides, and if it throws the answer is "deny".

When it turns false mid-gesture, the app gets `ACTION_CANCEL` at once and nothing more of that gesture. If you already know the
condition changed, call `AppPaneView.reevaluateInteraction()` to cancel immediately. Declined touches, Backs and focus
requests are reported as `PaneNotice.InputDeclined(reason = INTERACTION_GATE)` (above).

**Interactive is meant to say that a touch will land.** "Intended app on top and visible" isn't enough for that. It's already
true while the app's starting window (splash) covers it, while its own window is still `NOT_VISIBLE` to input, and while the
opening animation still moves it. At that point the activity's input sink takes the touch and the injection reports no error,
so the tap is lost silently.

So the companion confirms the app only when the input dispatcher lists its window as touchable, no starting window is on the
display, and the window is at rest (its frame is the whole display or unchanged since the previous look). A pane becomes
`Interactive` a little later because of this. If the dispatcher's text can't tell, a simpler rule applies (intended app on top
and visible, a frame seen) and the companion logs it. See "The `dumpsys input` parser" below.

To debug a lost first tap, read `PaneNotice.FirstTouch(TouchReport)` (`AppPaneView.firstTouch`), sent for every pane's first
touch-down. It has: delivered, time after `Interactive`, task focused and running, the dispatcher's focused window and last
focus request, the app window's input state and frame, a starting window, and `problem(…)`, the first reason the touch may not
have landed (also logged).

**Input delivery (companion 1.4.0, protocol 3).** A touch-down that arrives during a resize is declined, never held until the
resize is over. All panes' one-way `touch` calls arrive on one binder node one after another, so holding one would delay every
later touch of every pane, and the backlog would then go in at once with its old timestamps. The rules are:

- **Settling is a pane state.** Every size change (a resize, a surface of another size, a task moved onto the display, the
  move relayout) re-arms readiness. The companion reports `inputReady = false, settling = true` until the existing rule
  (touchable, no starting window, nothing without an input channel above it, at rest) holds again on the new size. The pane is
  `PaneState.Settling` meanwhile, and a touch-down is **declined and reported** (`SETTLING`), never held or delivered late.
  The pane returns to `Interactive` by itself. If it doesn't within `PaneDeadlines.settleMillis` (5 s), the surface is sent
  once more, then the pane fails with `PaneFailure.NOT_SETTLED`.
- **One ordered lane per pane, on both sides** (`SerialLane`). In the app, a pane's two-way calls and its touches go out in the
  order made, so a touch never overtakes the resize before it. One pane's slow call (an open that waits for the keyboard
  policy) never delays another pane. In the companion the one-way `touch` only queues and returns; the pane's events and its
  resize, surface, focus, move and close run on the pane's own lane. Both queues are bounded (64 events). An overflow drops
  the whole gesture, reported once as `BACKLOG`, with a cancel when its down was already sent. The app counts what it dropped
  in `WindowHost.gesturesDroppedHere`.
- **A gesture is delivered whole or not at all** (`PaneInput`). The touch-down and the final up or cancel wait for the
  dispatcher's verdict (`INJECT_WAIT_FOR_RESULT`); moves don't. A down that no window took drops the rest of the gesture,
  reported once (`NO_TARGET`), and is never re-sent. A gesture that can't finish (a resize, a suspend or a close mid-gesture, a
  lost up, a new down before the up) ends with a confirmed `ACTION_CANCEL`, so the app is never left with a pointer down. When
  the interaction gate closes between down and up, the pane view sends the cancel and the companion injects it confirmed.
- **One focus request per gesture**, from the pane view, right after the down on the same lane (Home no longer sends a second
  one). The companion skips it when the focused root task is already on the pane's display.
- **Accounting.** For every pane id the companion counts the gestures it received (`forwarded`), `delivered` (down and up
  confirmed), `declined` by reason, `abandoned` (the down reached the app, the gesture ended with a cancel) and `inFlight`.
  `delivered + declined + abandoned + inFlight == forwarded` always holds (`InputCounts.isConsistent`). Read them with
  `WindowHost.inputCounts(paneId)` or `LiveCounts.input`; to measure a test window, subtract two readings. A touch for a pane
  generation that isn't current is counted as declined `NOT_INTERACTIVE`. The pane view's `gesturesForwarded` equals the
  companion's `forwarded` plus `WindowHost.gesturesDroppedHere`.

**The `dumpsys input` parser and its fallback (protocol 3).** The text differs between Android versions and manufacturers, and
we don't have a sample from One UI 9. Text the parser can't read must not look like "no window listed", or the pane would fail
with `NOT_CONFIRMED` instead of using the fallback.

`TouchDiagnostics` reads any `N: name=…` line that carries a `displayId=N` field anywhere (quoted or not, a token hash or
`Window{… u0 …}` around the name, fields in any order or added, AOSP 13's `visible=`/`flags=` instead of `inputConfig`). When no
line of the pane's display can be read, the answer is **unknown** and the simpler rule above applies. "No window of the app is
listed" for 3 s also counts as unknown.

To capture what the parser sees, run `adb logcat -s AutobahnWindowsDiag:I`. It logs once per pane generation at its first look,
and once whenever the text couldn't tell. For the pane's display you get the sections found, how many lines name the display,
and per window line its field names, input state and frame. Every window name is reduced to a package (`pkg/…`) or a kind
(`transition snapshot`, `<other window>`).

**The 1 px relayout after a task move (companion 1.4.0).** After a move, input can still list the app's windows on the old
display and drop touches on the new one until the app lays out again. Resizing the target display by 1 px and back fixes that,
but those are two size changes, so an app that doesn't handle them is recreated twice. The companion therefore does it only
when, about 200 ms after the move, `dumpsys input` still lists the moved app on the old display or can't tell, and counts it
(`LiveCounts.relayouts`). We don't know whether retail builds need it at all.

**A recreated host activity keeps its panes.** If a pane view is released because its activity is being recreated
(`isChangingConfigurations`: rotation, a window resize or dark mode in an activity that doesn't handle them,
`Activity.recreate()`), the pane is suspended, not closed. The companion keeps the display and the app's task. The new
activity's view takes the pane back with its new surface when it binds the same pane id and generation
(`PaneNotice.Reattached`, `WindowHost.reattached`). The app isn't started again and keeps its state.

If no view takes it within `PaneDeadlines.reattachMillis` (5 s), it's closed like any other release
(`WindowHost.reattachExpired`): the companion releases the display and removes the app's task. A view that binds the same pane
id and generation later opens a new pane. If the mode isn't on, a release closes the pane at once instead of parking it.

Every park has its own grace timer (a token from `PaneOwnership.park`), and only that timer can close it. Otherwise the timer
of an earlier park could end a later one of the same pane id and generation, for example after two quick rotations.

A park that ends another way (taken back, replaced by a newer generation, discarded, released) cancels it; parking again
while parked keeps the first deadline. A parked pane that ends by itself is forgotten at once and its timer cancelled.
When the companion goes away, it stays `Failed` with `COMPANION_GONE` (it isn't counted as expired and nothing is sent to
a later companion).

When Autobahn's process ends, the companion still releases every display and removes the panes' tasks (the death notice of its
event channel, `releaseAll`). The display is released even when removing a task throws.

**A pane the host still has a place for is kept, too.** `AppPane(keepWhenReleased = { … })` is asked when the pane leaves
the composition. Return true (with an activity that isn't finishing) to park the pane the same way for
`PaneDeadlines.keepMillis` (10 min). A stand-in replaces the released view (`ParkedOwner`), so no window is held for it.
The display has no surface meanwhile, and the app is stopped like one in the background.

Then tell the host what you still need: `WindowHost.keepOnly(id to generation)` closes a kept pane whose window was closed in
the meantime, and `releaseKept()` closes them all to give memory back. `keptOutOfSight` counts them.

Autobahn keeps apps this way while Settings or the car companion page is open and when the car display goes away. It lets them
go when Android reports memory pressure or `MemoryInfo.lowMemory` is set. It checks that every 15 s while any is kept
(`panes/KeptApps.kt` in `:app`), because Android 14 and later no longer report it to an app in front. When a layout change
shows the same app in another window, Autobahn binds that window with the app's old pane id and generation (`AppPaneTracker`),
so it's a handover.

Android hides an app whose display has no surface. So from the suspend until the app is seen again, `PaneMachine` doesn't treat
"not visible" as the app leaving; its task being gone still counts. An app that doesn't come back within the confirm deadline
fails with `NOT_CONFIRMED`. An app that ends underneath another screen is reported as `CLOSED` after `COVERED`.

**A place or a route in the pane (companion 1.7.0, protocol 6).** `WindowHost.openLink(paneId, generation, links)` hands
the pane's app the first link it accepts, on the pane's display, and says which one Android started. The companion
(`openLink`) takes only `geo:`, `google.navigation:`, `waze:`, `om:` and `osmand.api:` links, and Google Maps' address for a route with stops
(`https://www.google.com/maps/dir/?api=1&`, no other web address), of at most 2,000 characters
without spaces or control characters (`RequestRules.checkLink`), only for the app the pane was opened for, and only
through an exported activity the target policy allows. It never logs the link. A refusal opens nothing, and Autobahn then
uses the phone.

**A search in the pane's app (companion 1.10.0, protocol 9).** `WindowHost.search(paneId, generation, words)` has the app show what it finds, without the way
through its own pages. The app hands over words and nothing else (`RequestRules.checkWords`: one line, at most 200 characters). The companion builds
the intent: `ACTION_SEARCH` with the words as `SearchManager.QUERY`, only for the app the pane was opened for, and only for an exported activity that
takes it from any app (`CATEGORY_DEFAULT`) and that the target policy allows. `ERR_UNSUPPORTED` when there is none. It never logs the words. That an app takes a
search doesn't mean that it shows something for it, so whoever asks has to look.

**An app that may not be shown says so (companion 1.5.0, protocol 4).** An app can mark a window secure (`FLAG_SECURE`:
banking, private tabs, some players). Android draws black in its place on every display that isn't secure, including a
pane's. This module can't show those windows; it only detects them:

- Before a pane first counts as ready, the companion looks once at `dumpsys window windows` (read only) for the topmost shown
  window of the app on the pane's display and its `fl=` flags (`SecureWindows`). That adds one dump (100 to 300 ms) to each
  start.
- After that, the pane view copies 32 by 32 pixels of its own surface every 3 s. Only when they're one plain dark color does it
  ask the companion why (`explainPicture`, answered by `EV_PICTURE`), at most every 30 s while it stays dark (`PictureRules`).
  The answer comes from the window's flag, never from the darkness, so a dark app keeps working. Text the parser doesn't know,
  or no answer, counts as "not secure".
- An app that is secure from the start fails with `PaneFailure.PROTECTED` and is closed. One that shows a secure screen later
  keeps running, and the pane reports `PaneEvent.Protected(on)` until something can be seen again. Autobahn then says "This app
  can't be shown in a window" with Back or Try again, and Open on phone. On the car display it has Close instead of Open on phone.

Not covered: a player that protects only its video surface and leaves the window itself unmarked (the rest of the app
shows, the video is black), and the exact text of manufacturers' dumps.

**Every stage has a deadline** (`WindowHost.paneDeadlines`, `PaneDeadlines`):

| Stage | Deadline | Failure |
| --- | --- | --- |
| On screen and laid out, but no drawing surface | 5 s | `NO_SURFACE` |
| Requested, but not attached | 5 s | `NOT_ATTACHED` |
| Attached, but no real frame | 8 s | `NO_FRAME` |
| A frame, but the intended app never confirmed on top | 10 s | `NOT_CONFIRMED` |

The first missed deadline of a generation triggers **one** automatic retry, reported as `PaneNotice.Retrying(failure, reason)`
and counted in `AppPaneView.retries` and `WindowHost.automaticRetries`. Before the app was ever confirmed, that's a new
attempt; after that only the surface is sent again, and the app is never restarted. The second miss ends in `Failed` with that
`PaneFailure` and the sentence, and whatever the attempt made on the companion is closed.

So no pane stays in `Requested`, `Attached` or `FrameSeen` by itself. The lasting states are `Interactive`, `Suspended` (no
surface: off screen, screen off) and `FrameSeen` after you open another app in the pane. A view that isn't on screen hasn't
asked for anything yet and has no deadline. `PaneState.Failed(reason)` keeps compiling; `failure` defaults to `OTHER`.

**Two views, one pane id** (the phone's window and the car's `Presentation`): binding never throws, on any thread.

| A view binds … | Result |
| --- | --- |
| a newer generation than the one shown elsewhere | it replaces the older one (closed; its app task goes); the older one's view shows "Showing on another display"; `PaneNotice.Replaced` |
| the same generation shown by another view | **handover**: the app's display is pointed at the new view's surface (`setSurface`), the app is not started again and keeps its state; the earlier view shows "Showing on another display"; `PaneNotice.HandedOver` |
| (the newer view lets go: `release()`, or a bind to something else) | the pane goes back to the earlier view if it is still bound to it (`PaneNotice.HandedBack`); otherwise it is closed |
| an older generation than the one shown | ignored and counted (`WindowHost.olderGenerationsIgnored`); that view shows "Showing on another display"; `PaneNotice.OlderGenerationIgnored` |
| a negative pane id or a generation above 1073741823 | ignored; `PaneNotice.InvalidBinding` |

Binding the same values again does nothing, so two composed hosts never pull a pane back and forth. To take it back, call
`AppPaneView.claim()`. Notices go to `AppPaneView.onNotice`, `AppPane(onNotice = …)` and `WindowHost.notices`. A handover keeps
the companion's display, so the app is resized to the new view's size. As on any resize, Android recreates an app that doesn't
handle the configuration change itself.

**A pane on a still screen asks for one more frame.** `AppPaneView` shows its `SurfaceView` when the mode turns on. Inside a
Compose `AndroidView`, the `SurfaceView` can get its size in a layout pass that runs during the window's draw, after the
pre-draw in which a `SurfaceView` creates its surface. If nothing else changes on screen, no further frame comes: no surface,
no `surfaceChanged`, and the pane is never requested (`launchRequests` stays 0). So the view asks for one more frame when its
`SurfaceView` is laid out without a surface. The `NO_SURFACE` deadline covers anything else that keeps a surface from
appearing.

## Using it from the app

```kotlin
val host = WindowHost.get(context)              // one per process
host.mode                                       // StateFlow<ModeState>: Off, Connecting, On(version, caps), Lost(reason), Unsupported(reason)
host.stopCompanion()                            // Turn off
host.guide                                      // EnableGuide: command, steps, turnOff, description, stopCommand

AppPane(paneId = 1, generation = 1, target = PaneTarget("com.android.deskclock"),
    onOpenGuide = { /* show TurnOnAppWindowsPage */ }, modifier = Modifier.size(480.dp),
    interactionAllowedProvider = { policy.allowsAppInput() },   // asked per event; default: denied
    displayParams = PaneDisplayParams(densityDpi = null),
    controller = rememberAppPaneController(), onEvent = { e -> /* PaneEvent */ },
    onNotice = { n -> /* PaneNotice: handed over / back, replaced, ignored, retrying */ },
    look = PaneLook(/* colours, px */), cover = PaneCover("Couldn't start this app", action = "Try again"),
    onCoverAction = { /* bump the generation */ })
host.paneDeadlines = PaneDeadlines()             // the stage deadlines, settling and the re-attach grace (main thread)
host.inputCounts(paneId)                         // InputCounts (blocks): delivered + declined + abandoned + inFlight == forwarded
AppWindowsChip(mode, onClick = { /* open the page */ })
appWindowsStateWord(mode)                       // "On", "Off", "Starting", "Needs restart", "Not supported"
TurnOnAppWindowsPage(host.guide, mode, onTurnOff = host::stopCompanion)   // shizuku = rememberShizukuController(apk) by default
ShizukuController(gateway, apkPath, scope)      // state: StateFlow<ShizukuState>; attach, detach, refresh, onMode, allow, turnOn, openShizuku
```

`WindowHost.displayOf(paneId, generation)` tells you which display a pane's app runs on. You can call it from any thread. It
has an answer once the app was seen there, until it's out of sight, ended or replaced. The assistant uses it to read and
operate an app in its window.

`AppPaneView` is the same pane as a `View` (`bind`, `back`, `focusApp`, `moveTaskTo`, `release`, `claim`, `isShownElsewhere`,
`retries`). You can use it in an `Activity` and in a `Presentation` on a `VirtualDisplay` Autobahn owns. The app's pixels are
then part of that display's output, and a touch dispatched to the presentation in that display's coordinates reaches the app.

**What a pane says when its app is not on screen (`PaneSays`).** The pane shows the app's real icon and name, one line, and up to
two buttons. The line says that the app is starting (until its first picture), that it failed, that App windows is off (with
Turn on), or that the pane is on another display.

An app that ran here before and only comes back (a new surface, another view) has its icon and name there without a line, from the first
frame until it has drawn itself again. After 5 s it says that it's starting. While the phone is locked and for 0.7 s after, no
frame counts and no deadline ends the wait: Android doesn't show such an app then, and its lock screen's clock stands on the pane's display.
`AppPaneController.isWaking` is true while an app is waited for and nothing has to be said yet. Autobahn draws the app's last picture
over the pane meanwhile.

To show your own message, use `AppPane(cover = PaneCover(…))`. It replaces the pane's own words and can also cover a running app
without affecting it. Autobahn uses it for Try again in a failed window (`panes/WindowCover.kt` in `:app`). Set your colors and
sizes with `look = PaneLook(…)`; Autobahn's buttons are 56 dp on a phone and 76 dp on a car display. The cover takes every touch
on it.

**Several apps touched at once.** Each pane counts its own fingers (`PaneFingers`): the first one on it is a touch-down for its app,
whatever the others do elsewhere, and two on the same pane are one gesture. Compose hands every embedded view the whole event, with the
fingers on other panes in it, so `AppPane` takes the touches before Compose's own handler does.

**Covering a divider resize.** `AppPaneController.prepareResize` copies only the bound pane's own surface in memory and
waits for an opaque frame before the edit. `ResizeCover` keeps the picture at the size it has, and the host says where
it stands (`placePicture`). The room around it, and a protected or unavailable picture, is `PaneLook.background`. After
a matching `Resized` event, with an interactive pane at the target surface dimensions, `CoverRules` looks at small frame
samples. The cover goes after three similar ones that reach every side. For dark apps and moving content it goes 32 ms
after the pane has settled and drawn. Room the window gained that is black where the app wasn't black before keeps it,
up to the 1.8 s fallback. The samples are a heuristic. The cover drops its references on reveal, cancellation, handover or
detach. Neither the copy nor the samples go to disk or diagnostics.

The pane takes no new touches from the moment `prepareResize` is called until the cover starts to fade. A touch let in just
before the resize moves Android's focus to the app, and the next one, on the cover, moves it back in the middle of the size
change. Android 17 then waited 2 s for that change to time out (seen on a Galaxy Tab S11).

### While the phone is locked

Apps in panes neither draw nor take touches then. That follows from the display flags above. Autobahn (`panes/PhoneLock.kt` in
`:app`) shows "Unlock your phone" in the car display's windows meanwhile, and doesn't count an app that only went out of sight as
closed. When you unlock the phone, it retries the panes that failed meanwhile, and after 3 s those whose app hasn't come back.

**In the car they may go on.** `WindowHost.carConnected(display, may)` tells of every connected car: the name of this app's own display that is its picture, and what
the person lets it do (`CarMay`: stop with the lock, go on once the phone was unlocked, or go on). Null says that it is gone, and ends it at once. It is about panes
composed with `AppPane(onCar = true)`. The companion decides (`LockRule`) and answers every call by its number. `WindowHost.lockWord` has the answer about the latest one, or null
until it comes. Besides what becomes of the apps, it says what keeps the phone closed beyond its lock (`LockBar`): Lockdown and the like, another user, or an
Android that doesn't say. Autobahn closes the whole car with the first two, also one whose apps were to stop anyway.

| `WhileLocked` | When |
| --- | --- |
| `OFF` | No car, or one whose apps stop with the lock |
| `UNSUPPORTED` | Capability `WHILE_LOCKED` is missing: Android before 15, or one that made no such display in a trial when the companion started |
| `NO_CAR` | `dumpsys display` has no virtual display of that name, of this package and uid |
| `UNLOCK_FIRST` | There is a `LockBar` (`dumpsys trust`, `strongAuthRequired`), or was since the phone was last open. If the car needs an unlock first, also: the phone wasn't open since the call, or the display was gone for more than a minute. One missing answer of Android's is bridged for 3 s |
| `ON` | Otherwise |

It looks once a second, and at once when the phone locks or opens or the car display appears. The [reasons](../DECISIONS.md#4-locked-phones) and
[what it protects against](../docs/PRIVACY_AND_SECURITY.md#apps-in-the-car-while-your-phone-is-locked) are elsewhere. How it works:

- **Two kinds of display.** A display stays what it was made as, so the companion makes one of the other kind, moves the pane's tasks there
  (`moveRootTaskToDisplay`), gives it the pane's surface and releases the old one. The app keeps its task and its state. That
  happens when a pane comes to the car or leaves it, and when the answer changes.
- **The surface goes over only once the old display draws nowhere** (`Platform.awaitUndrawn`, from the compositor's list). Handed over
  earlier, the pane now and then stayed black for good. Never test a surface with a producer of your own: that hung the compositor, and
  with it Android, for a minute.
- **The phone's screen goes off.** Android 17 has every virtual display that others can see share the phone's power, whatever
  `OWN_DISPLAY_GROUP` says, and lays a black layer over each. So the pane's picture stands still, and once its display is off it gets a
  new one. A display made while the phone sleeps stays on after `requestDisplayPower`, and has no such layer if it gets its surface only after
  Android switched it off once (`Platform.stayOn`). Earlier, both windows stayed black until the phone woke, five times in five on one path. The
  companion looks for the layer for 3 s more and replaces a display that has it. On the emulator two windows were
  ready 0.1 and 0.3 s after that.
- **Touches while the screen is off.** Android drops injected touches for a sleeping display, but not those of an input device that belongs to
  one that is on. `PaneTouchscreen` is such a device, a multi-touch HID one through `/dev/uhid`, tied to the pane's display. It doesn't wake the
  phone. Whether a window took a touch can't be seen, so the counts take it as delivered. Keys are injected as always.
- **The keyboard** must be sure to open in the pane. Without the local keyboard policy the pane stays behind the lock.
- **No ordinary display is made behind the lock** (`CompanionServer.hold`). Android puts its lock screen on such a display. A pane that may not go on any more keeps the
  display it has, without its surface, and takes no input. It gets an ordinary display once the phone is open, or is closed after 3 s if the car may not be used any
  more. `openPane` refuses a pane behind the lock that isn't to go on.
- What can't be moved to an ordinary display when it has to be is closed.
- **Displays go one at a time** (`DisplayPace`), and only once nothing has happened to any display for 0.15 s and none was made for a second. Our own changes to displays then wait
  a moment. Android 17's SystemUI misses that a display went away if another comes, goes or changes in the same few milliseconds, and never forgets it then. When the phone
  locks it makes a lock screen for every display it knows. One for a display that is gone lands on the phone's own screen, over the real one, and takes every touch:
  two clocks, and no swipe opens the PIN screen. **Restarting the phone cures that**; screen off and on doesn't. It happened when panes changed their display, never in a
  build where they didn't. It can still happen, when SystemUI is busy enough: about 1 display in 480 on the emulator, and once the phone got stuck. So Autobahn has apps go on behind the lock only if the person turns
  that on. SystemUI also crashed over displays that were gone after 6 to 20 ms.
  [How it was found and measured](../docs/evidence/windows/emulator-api37-20261230-known-cars/README.md#the-lock-screen-that-no-swipe-opened).
  After 10 s without stillness a display goes anyway, and if the companion is killed all of them go at once.

The interface calls the companion "the helper"; code and logs keep the name. App icons and names come from the package manager,
read off the main thread because it hits the disk, and cached for the last 32 packages (`IdentityCache`; an app that isn't
installed is asked again next time). Until it answers, the placeholder shows no icon and the document's label or the package
name.

The library's manifest adds the companion's provider, Shizuku's provider and a `<queries>` entry for the Shizuku app (above). Add
`<queries>` to your app's manifest for the apps it shows.

## Android versions

| Android | App windows |
| --- | --- |
| 12 and later (API 31+) | Supported. The platform calls it uses exist by name from Android 12, but may behave differently between versions |
| 10 and 11 (API 29–30) | Not supported. Top-activity reporting, moving tasks and the keyboard policy use Android 12+ calls. The companion reports them missing and the app shows `Unsupported`. The APK installs (`minSdk` 29), but you can't get past App windows setup |

## Possible future work (not built)

A keyboard that types into panes without the system keyboard.
