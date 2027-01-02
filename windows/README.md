<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:windows`: other apps, inside Autobahn

This module runs your other apps live in Autobahn's windows. Android won't let an ordinary app put someone else's app
on a display it made, so Autobahn has a helper: the **companion**. It's a second process, started from the same APK,
with the rights of the `adb shell` user. The app's own texts call it "the helper".

Home waits until the companion is connected. It isn't a general remote control: it works only for Autobahn, and only
in windows Autobahn opened. What that means for the user is in [Privacy and
security](../docs/PRIVACY_AND_SECURITY.md).

## Start here

- [The main package](src/main/kotlin/dev/quantumbagel/autobahn/windows/) has `WindowHost`, the app's side of it all.
  There's one per process, and its `mode` says whether the companion is there.
- `pane/AppPane.kt` is the composable that shows an app. `AppPaneView` does the work, `PaneMachine` has its states.
- [IWindowsCompanion.aidl](src/main/aidl/dev/quantumbagel/autobahn/windows/wire/IWindowsCompanion.aidl) is everything
  the companion can be asked for, with comments.
- `companion/CompanionServer.kt` answers those calls in the other process. `companion/Platform.kt` is the only file
  that touches Android's internals.

To open an app, `AppPane` gets a pane number, a generation and a package. `WindowHost` asks the companion, which makes
a virtual display that draws into the pane's surface and starts the app on it. The pane then waits for a real picture
and for the right app on top. Only then is it `Interactive`, and touches go through. If a step takes too long, it
tries once more by itself. After that it's `Failed`, and a new try needs a new generation.

## Turning it on

Both ways run the same program. Shizuku needs your permission first. The setup page explains the
helper’s debugging privileges, when it can reconnect a service you already enabled, and how to turn
Bluetooth media audio back on if a connection ends partway through a change.

With [Shizuku](https://shizuku.rikka.app), on the phone alone: start Shizuku with wireless debugging or adb, then
follow the page in Autobahn. We refuse a Shizuku that runs as root. `ShizukuController` has this route, and
`ui/HelperRoad.kt` decides which stops of it are done. With permission in place, `WindowTurnOn` in `:app`
starts the companion automatically when either display shows setup, until somebody taps **Turn off**.

### From a computer

```sh
adb shell 'CLASSPATH=$(pm path dev.quantumbagel.autobahn | cut -d: -f2) app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain'
```

It prints what happened and returns, and you can unplug the cable. To see what the companion does, use `adb logcat -s
AutobahnWindows`. To end it, tap **Turn off** or run `adb shell pkill autobahn-appwin`.

It also ends when the phone restarts and when you install Autobahn again. So while you work on the code, **run that
command after every install**.

## What the companion opens

We don't want a bug in the app to become a hole in the phone, so the companion checks everything itself.

`CallerGate` only answers the uid of the Autobahn it was started from, for the phone's main user. `TargetPolicy` then
decides what may be opened: an app's launcher entry, or another activity that app has made public. It never opens
Settings, permission dialogs, the package installer, other sensitive system pages, or Autobahn itself. If an app in a
window leads to one of these, touches stop there and Back still works. The app can't change that list.

The displays have to be public, or the keyboard can't open on them. That also means that any app can start something
there, so the companion looks a few times a second and removes what doesn't belong.

Links are for maps only, and `key` takes nothing that types. If you add a call, make it as narrow as you can, check
its input in the companion, and raise `Wire.PROTOCOL` so that an old companion is noticed.

## While the phone is locked

Apps in windows stop when the phone locks. They don't draw and don't take touches, and the car shows "Unlock your
phone" in their place. `:app`'s `PhoneLock.kt` takes care of that and wakes them up afterwards.

The companion can also keep a car's apps running behind the lock (`LockRule`, `WindowHost.carConnected`). **Autobahn
doesn't offer this.** Android 17 can miss that a display went away. It may then put a second lock screen over the
phone's own, which no swipe opens, and only a restart helps. `DisplayPace` makes that rare, but not rare enough.

## Test it

```sh
./gradlew :windows:testDebugUnitTest
```

These cover the rules, such as who may call and what may be opened. Everything else needs a device, the
[probe](../probe/README.md) and the companion in the right state. [tools/check.sh](../tools/check.sh) explains the
order in its header. Start the companion from the **test** APK there, or the tests time out waiting for it.

## Things that cost us hours

About touch:

- Input is refused until you allow it. Pass `interactionAllowedProvider`, which is asked for every event.
- An app can be on screen and still not take touches. A tap at that moment is lost without a word, so we ask Android's
  input service first. Each of those calls holds up all input for a moment. Don't make them more often.
- While a window changes its size, a new touch is refused and never kept for later. All windows share one line to the
  companion, so waiting for one would hold up the others.
- A window gets one size at a time (`PaneSizes`). Android makes a transition of each change, and when several piled up,
  they ran into its 2 s timeout one after another. While one settles, we remember only the latest size asked for.
- If a touch didn't arrive, `PaneNotice.InputDeclined` tells you why.
- On Android 13 and 14 the keyboard closed after every letter, because touching a key also gave Autobahn's window the
  focus. `OneFocus` prevents that. An activity that shows panes must pass its touches through `OneFocus.touch`.

About windows:

- `Platform.startOnDisplay` asks Android to skip its launcher animation. Actions inside the app still
  use the app's own transitions. The first visible buffer can be a splash, so we wait for the app's
  window too.
- After suspension, `FrameWatcher` compares small brightness samples while the window wakes. It
  accepts 40 ms of little change or 200 ms of continuous motion after the first nonblank sample.
  A fresh launch doesn't need this comparison. It's separate from waiting for a resize.
- Cancelling a placement invalidates its pending copy. A set preview must never capture an unfinished
  resize from underneath a cover.
- `PaneEvent.AppLeft` has a reason. Only `CLOSED` means that the app is gone. With the others it's still there, and
  starting it again would lose its state. The companion says itself when only the phone's sleep or lock hides an app,
  because the phone may be awake again by the time we hear of it.
- When the phone turns, Android recreates the activity. The pane waits a few seconds for its new view, and the app
  doesn't notice. Keep the same pane number and generation.
- Call `AppPaneController.finishPlacement` after a prepared edit lands or is cancelled. A window that kept its size
  gets no resize event, so its picture would otherwise stay until the timeout. When the new frame is ready,
  the old one disappears immediately. Fading between two layouts showed the text twice.
- A size nobody announced, like when the phone turns, is covered in the same frame by `ResizeCover`, with the app's last
  picture or its icon. Until that goes, `AppPaneView.paneState` says `Settling`, because a touch wouldn't reach the app.
  During a set switch, `canShowResizePreview` lets the dashboard keep the picture already on screen.
  Redaction and the end of the resize both withdraw it.
- Showing the same pane and generation in a second place moves the app there, with its state.
- Apps can forbid being shown (`FLAG_SECURE`), as many banking apps do. Android paints them black and we can only say
  so. A player that protects just its video isn't noticed.
- Never test a surface by drawing into it yourself. That hung all of Android for a minute.
- When you move an app to another display, give the new one the surface only when the old one has stopped drawing.
  Otherwise the window sometimes stays black for good.
- Take a surface away from a display only with `Platform.blank`. Samsung holds the whole device at 60 Hz while some apps
  show, and forgets to stop when their display goes off. `blank` lifts that.
- `dumpsys` prints something different in each Android version. If the parser finds nothing, treat it as unknown,
  never as "no".

Android 13 is the oldest that works. Before that, the shell user may not make the displays we need. On 13 we've also
seen Android's whole screen system crash and restart while opening windows. We can't prevent that, so start the
companion again afterwards. [TESTED.md](../docs/TESTED.md) says what ran where.
