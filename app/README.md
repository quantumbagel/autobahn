<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:app` — Home, the dashboard and the glue

The Android app: Home on the phone, the single dashboard renderer, settings, and the adapters that connect the other
modules. See [Architecture](../docs/ARCHITECTURE.md) for who owns what, [Design](../docs/DESIGN.md) for how it looks and
talks, and [Privacy and security](../docs/PRIVACY_AND_SECURITY.md) for what's stored and sent. This page covers behavior
that crosses packages: the App windows requirement, the desk, the edge and opening notifications.

Run the JVM tests with `./gradlew --offline :app:testDebugUnitTest`. Instrumented tests use the app's real data, so read
the header of [`tools/check.sh`](../tools/check.sh) before running them. The last full run was on an
[emulator, 2026-12-24](../docs/evidence/app/emulator-api37-20261224/README.md).

## Where to look

Start in [the main package](src/main/kotlin/dev/quantumbagel/autobahn/) with `AutobahnApplication` and `MainActivity`.
For a dashboard interaction, follow the intent through `home/` to [the editor](../core/README.md), then look in
`render/` for what the phone, car and preview draw.

| Packages                                          | What they own                                                                 |
| ------------------------------------------------- | ----------------------------------------------------------------------------- |
| `app/`, `home/`                                   | Startup, service wiring, recovery, Home state and intent handling             |
| `ui/`, `render/`, `theme/`                        | Screens and panels, the shared dashboard surface and its input, appearance    |
| `panes/`, `banners/`                              | Hosted apps, notifications, replies and phone calls                           |
| `carlink/`, `drive/`, `display/`                  | Projection sessions, vehicle signals and policy adapters, display preferences |
| `talk/`, `places/`, `media/`, `clock/`            | Assistant and automation adapters, navigation, media sessions and time        |
| `day/`                                            | Timers, reminders and lists: Android's alarms, ringing, the panel, the page   |
| `web/`                                            | Web pages in a browser window on the phone                                    |
| `onboarding/`, `settings/`, `prefs/`, `mounted/`  | First run, settings pages, stored preferences and starting on power           |
| `profiles/`                                       | Layout sharing, backups and restore                                           |
| `extensions/`                                     | Where a feature adds vehicle signals and assistant tools                      |

[res/](src/main/res/) holds icons, strings, themes and Android XML configuration. [src/debug/](src/debug/) adds
Developer tools. [src/test/](src/test/) contains local tests and reusable fixtures; [src/testDebug/](src/testDebug/)
adds simulated-car flows including [ProductTest](src/testDebug/kotlin/dev/quantumbagel/autobahn/ProductTest.kt).
The [device scenarios](src/androidTest/) are separate.

**Licenses** (`settings/LicensePages.kt`): Settings → About lists everything in the APK, from [assets/licenses](src/main/assets/licenses/). A new library needs an entry in `index.txt` there, or the
[release check](../tools/README.md#checks) fails. [Third-party notices](../THIRD_PARTY_NOTICES.md#in-the-app) say where the texts come from.

## App windows comes first

Home and the dashboard stay behind setup until [App windows is on](../DECISIONS.md#app-windows).
`ui/RequiredWindows.kt` checks `WindowHost.mode` and Home's state for both displays. While setup is showing,
`AutobahnApp` remembers where you were going, and `CarDashboard` shows instructions instead of composing the workspace.

**Web pages** (`web/PageWindows.kt`). The browser opens in a window as any app does, the one that is there or else the usual one. Then Autobahn starts it once
more with the address on that window's display, as any app may, since [those displays are public](../windows/README.md). The companion isn't asked: its links are for
maps only. This works while Autobahn is in front on the phone. In the car it wouldn't, so there is none ([decision](../DECISIONS.md)).

Automations check too: `talk/LiveHostingExecutor.kt` makes sure App windows is available before a rule opens an app.

## The phone's lock (`panes/`)

`CarWhileLocked` follows the connected car. It knows it by a `CarMark`, looks up the person's answer in `CarsWhileLocked` (in `carlink/`) and says whether
the car may be used now: `CarNow.open`. Every session over a cable is a new stay (`CarStay`), and so is another car over wireless. Until it is
open the car display shows only `CarLocked`. `CarDashboard` isn't composed then, so no car display exists for the rest of the app: no
Talk, no messages, no sound. The one answer there was for all cars before is tied to a car only while the phone is unlocked.

It tells `:windows`' companion of every car and goes by its word. A trusted car shows nothing until the companion has answered, for 3 s at most. Its apps stop with the lock as in every other car: that they may go on is built (`apps` of `CarWhileLocked`) but [not offered](../DECISIONS.md#4-locked-phones). What Android wants beyond a lock
closes every car, and is remembered until the phone is unlocked (`barred`), whatever becomes of the companion or the cable. A car that is open stays open when the companion starts
or ends.

`PhoneLockWatch` follows the lock and says how the windows of each display feel it: `on(onCar)`. They differ while the apps in the car's
windows [may go on](../windows/README.md#while-the-phone-is-locked). Window covers, routes, set
pictures and the assistant all go by `PhoneLockWatch`. Alerts can be opened and answered in the car while its apps go on.

A route for the car opens a map in the car's windows if none is there (`RouteWindows`): the phone may be in a pocket. While the phone can't show
anything, `IntentNavigation` opens nothing on it.

For crash recovery, see [safe start](../docs/DESIGN.md#when-something-fails). For first launch, Turn off and reconnection,
see the [device tests](../tools/check.sh).

## The desk (`render/`)

One renderer, `DeskSurface`, draws the phone, the car display and every picture of them.

| File | What it owns |
| --- | --- |
| `DeskSurface` | Puts it together: which windows are composed, and what a press, a pull or a drop sends to the editor |
| `Desk`, `Glide` | Where each window is drawn now, the line in the hand, and the spring that moves everything |
| `DeskWindow` | One window: an app, its corners, and its last picture until the app has drawn itself again |
| `DeskLines`, `DeskSizes` | A line as a control, and the drawings a press on it brings out |
| `DeskEdge` | The six places, and Undo |
| `DeskPlans`, `DeskMemory` | `:core`'s `SetPlans` as the intents of a hand, and its `SetMemory` with the `Pictures`. Shared with `HomeController` and the assistant |
| `Strip`, `SetHands`, `SetView`, `AppRun` | The strip of sets and how far away it is, every gesture on it, and the set view, which is kept composed out of sight while it is closed |
| `Carry`, `Pull` | An app in the hand, and one that is pulled out of the edge |
| `Pictures` | How apps looked last, on one display. In memory only, and empty while the phone's lock stops the apps there. `AppContainer` drops them with the app, with the lock, and 5 s after another app covers Autobahn |

- **Apps are laid out once.** While windows move, `DeskWindow` only draws them elsewhere and crops the app's surface to match. When the
  document changes, each app that gets another size is first covered by a picture of itself (`AppPaneController.prepareResize`).
- **Which apps go on:** those on screen, in the last set, brought back by the edge, guiding or playing. The others leave the composition.
  `:windows` keeps their task for an hour with its display off, or until memory is short.
- **Functions inside the composable are handed on as lambdas, not as references.** Compose takes two references to the same local function
  for equal, so the old one, with the document it saw, would stay.

- **Every window is an app.** `OwnTile` is for the few Autobahn draws itself: the notice of a safe start, and three in debug builds
  (`TestTiles`) that the device tests press. Nothing offers them. A widget in a layout from an earlier version is dropped when the
  layout is [read](../core/README.md#storage), in a backup or a shared layout too.

## What the edge says (`ui/DeskHost.kt`)

`edgeState` gathers it from the services that know: `RouteNotices` for the turn, media sessions, `BannerSlot.fresh` for the app with
something new, `PhoneCalls.going` for a call. An app that is on screen isn't said again. `ui/EdgePage.kt` is the page that comes out of the
edge, for notifications and for Talk.

## Saying something unasked (`banners/`)

`SpokenMessages.announcer` says a sentence that nobody asked for just then, as a timer will. No feature uses it yet. Settings, Developer in a
debug build has two buttons to hear it.

- **What it gets:** a sentence, a sound before it, and an `Urgency`: `PASSING` is dropped after 20 s of waiting, `DUE` after 30 minutes.
- **It waits** while Talk listens, works or speaks, while a message is read or answered, and while the phone rings or a call goes on. It
  interrupts none of them and never opens a microphone.
- **It lowers music,** and is heard in the car while a car display runs, else on the phone, in a voice that works offline.
- **Pressing Talk ends it** for good. After a call it starts again.
- `say` returns how it ended, so that a feature can show what wasn't heard.

It has no sound path of its own: `MessageVoice` speaks, `VoiceTurn` decides who may, and `TalkSounds` plays the sound.

## Timers and reminders (`day/`)

`DayOnPhone` holds `:assistant`'s `Day` for the whole app, with the assistant on or off and in a safe start.

- **On time.** `DayAlarms` sets one `setAlarmClock` for whatever is due next. `ClockReceiver` sets it again after a restart, an update or a changed clock,
  and is enabled only while something waits.
- **The car's events.** `DayEvents` looks at the car twice a second while one is connected and a reminder waits for it, with `:vehicle`'s `TriggerWatch`.
- **Ringing.** `DayRinger` says what is due through `SpokenMessages.alarms`: in the car through its speakers, else here after the phone's alarm tone. A timer
  rings for two minutes, an alarm for ten, a reminder is said once. It waits for a call and for Talk, and pressing Talk hushes it.
- **Answers.** `DuePanel` on both displays (in `RoadOverlay`, so the knob works), the notification, the assistant and `DayPage` all write to the `DayBook`. The
  ringer follows that and falls silent. In the car nothing depends on the phone's notification. While Autobahn is in front on the phone, the notification
  is there without coming out, because the panel says it already.
- **The alarm's sound.** From Android 17 on, an app that isn't on the screen can only be heard as an alarm (`USAGE_ALARM`, with the exact-alarm permission). So the tone,
  the voice and its audio focus use that on the phone. `RingService` keeps the phone awake for it.
- **Permissions** are all in `DayPermissions`, which also has their entry for "Ready for the car".

## Messages and calls for the assistant (`banners/`)

`ShadeMessages` and `AssistantCalls` give the assistant what [its tools](../assistant/README.md#messages-calls-and-contacts) need. Both use the owners a touch uses: `directReply`, `PhoneCalls` and
`BannerSlot`.

- **A use of its own.** `BannerAccess.assistant` is a fourth switch of the one listener, on the Notifications page and on **Ready for the car**. It shows nothing by itself, and reads although summaries are off.
- **Looked at when asked** (`Shade`). Nothing is kept: each request, and each reply, goes through the notifications as they are then. That is also why messages that came before Autobahn started count.
- **What counts:** a conversation (`MessagingStyle`) or a notification of the message kind, of this profile, not secret, not from an app that is muted here. Of a conversation, what came since the user's own last message.
- **Locked.** In a car session the phone's lock makes no difference to the assistant. The page keeps its own rules: what it shows then is a setting, and its Reply by touch needs the phone unlocked or a car that is allowed (`CarNow.trusted`). Opening a message on the car display needs the phone unlocked.
- **Calls** use the buttons of the call's notification if **Show calls on the car display** is on, else Android's telecom service. `AssistantCalls` then looks whether it rings or a call goes on, by that notification
  or Android's sound mode, before it says what happened.
- **Android's own phone app** has no call style, gives a lasting notification no kind, and over the lock doesn't even ask for the screen while it rings. `callState` then goes by the sound mode, and only for the default phone app. Its
  Answer, Decline and Hang up go through `AndroidTelecom`. A missed call it tells only by its channel (`missedCall`). Telecom's own media session, for a headset's button, is no music (`AndroidMediaSessions`).

**As the listener connects,** it goes once through what is there. Before, a message, a ringing phone or a running route from before Autobahn started stayed unseen. Messages are listed with their own age and
without a banner.

## The phone and Autobahn by voice (`talk/`)

- **`PhoneControls`** changes the phone's media volume, Do Not Disturb, flashlight and brightness. Other apps' sound reaches a car over Bluetooth, not through Autobahn, so it follows
  that volume and then the car's knob. What Autobahn says goes to the car as samples and follows only the knob. From the background Android 17 ignores a volume change silently, so it is read back.
- **Brightness** is that of Autobahn's own window (`WindowBrightness`), which needs no permission. It ends when Autobahn leaves the screen or the phone's slider is moved.
- **`OwnAutobahn`** sends each setting to the owner a tap goes to, and reads it there. `ConnectionWords` has what happened to a connection and what helps, without a technical word.
- **Only calls** (`BannerSlot.onlyCalls`) lists messages without popping them up until the car is gone. Alarms and missed calls still come up.

## Opening a notification (`banners/`)

- Open uses the notification's own activity link, which must come from the same app and the same user. Android 10 and 11
  can't tell whether a link opens an activity, so Open isn't available there.
- The link works once, within 30 s, and only while access, the lock state and the notification itself still allow it. If
  it fails, Autobahn doesn't retry or open the app's start page instead.
- The notification leaves the list once Android took its link. If that failed, it stays there. The car display never opens one on
  the phone: without a window for the app it says so.
- Android can accept the link without showing the right screen, or show it on another display. If an app withdraws its
  notification while it starts, open the app by hand.
- Summaries and private text have separate switches. Replying is a separate action each time.
