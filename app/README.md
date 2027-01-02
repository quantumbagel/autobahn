<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:app`: Home, and everything coming together

This is the Android app itself. It draws the windows and the edge around them, on the phone and in the car. It has the
settings and the setup, shows notifications, and connects the other modules. If two modules need to know about each
other, the code for that goes here, so that neither has to.

It deliberately decides little. Whether a window fits is up to [`:core`](../core/README.md), whether the car is parked
up to [`:vehicle`](../vehicle/README.md), and what the assistant may do up to [`:assistant`](../assistant/README.md).

## Start here

In [the main package](src/main/kotlin/dev/quantumbagel/autobahn/):

- `app/AppContainer.kt` creates everything and plugs it together. It's long, and it's where you find out who talks to
  whom.
- `home/HomeController.kt` holds what Home shows and handles what you do there.
- `render/DeskSurface.kt` draws the interactive windows on the phone and in the car.
- `ui/AutobahnApp.kt` is the phone's side, `ui/CarDashboard.kt` the car's.
- `talk/AssistantHost.kt` gives the assistant all it needs from the app.

Say you drag the line between two windows. `DeskSurface` turns that into a `HomeIntent`. `HomeController` has it made
into an edit and submits it to `:core`'s `ScreenEditor`. If the editor says yes, the new document comes back as state,
and the windows glide to their places. What you say to the assistant ends up in the same editor. Please don't add a
second way.

The other packages: `panes/` has the windows with apps, `banners/` notifications and calls, `carlink/` the car,
`places/` routes, `media/` music, `onboarding/` the setup and `settings/` the pages.

## App windows comes first

Autobahn can't show apps without [App windows](../windows/README.md), so Home and the car's screen wait behind a setup
page until it's on (`ui/RequiredWindows.kt`). The car's page says what's wrong and keeps Exit. Don't add a way around
it, not even for tests. With Shizuku running and permission granted, setup starts the helper on its own.
After **Turn off**, it waits for you. If you use adb, start the companion again after every install.

Anything that shows an app asks `home/Capabilities.kt` first. If it can't be shown, the user is told why and nothing
changes.

## Opening Autobahn

After setup, `ui/CarCompanion.kt` is the default. **Open on this phone** opens the dashboard, and the car
button at the top of Apps brings you back. The sliders beside it open Settings. `ui/CarCompanionState.kt` keeps that choice while you visit Settings or rotate the
phone. Starting from Android Home or opting into **Start in dashboard** takes you straight to your apps.

`ui/SavedDashboardPreview.kt` uses the car's layout and the shared solver to show app icons. Reading the preview
must never open an app, write a layout or consume a recovery notice. A name and photo you choose in the companion
belong to the display's key and stay on the phone.

The phone and the connected car have separate button positions in Settings → Display. Changes for the car go
through `OnDisplay`, just like a tap there. Back on the car shows the app it will reach, unless a panel is in front.

Taps, edge pulls, voice and notification links use `SetPlans.going`. A window joins the current
set wherever there's room. A full set stays together and the new app opens on its own. The grid
doubles as the empty dashboard, so the edge still accepts pulls before you open a window.

Pushing a window away and choosing **Remove from this set** do the same thing. The app stays open.
A window that's open in several sets keeps the same task and its last surface size while it's out of sight.

The grid starts with the apps you pinned in Settings, then the rest by name. Earlier launches never move
the icons. Open takes you back to an existing set. The **+** beside the row adds it here. A background app
outside every set opens in the current one if it fits.

On a short edge, Undo sits just inside the dashboard. A resize has one Undo. You can inspect another
set after closing a window and still undo the close within the original time. Android’s accessibility
timeout applies. Both the edge and a notice check that the same edit is still current.

Under Apps, tap a window’s icon for Remove or Close. Larger previews also have ×. A shared app
offers removal from just this set and shows how many sets a close would affect.
Drag the preview into Apps to remove the set, or to close the app if it's the last window. The target
shows what will happen before you let go.

While you drag an app or choose **New set**, each gap between previews shows a **+**. Both gestures
use `Strip.gapBefore` and pass the ID of the following set to the editor. The gap takes priority over
the extra touch area around either preview.

If you close Apps while holding an app over a set, that preview fills the dashboard. `Strip.placingIn`
keeps the same destination and the same placement outline until you drop or cancel. While it's open,
you can't drop on a hidden button or scroll to a different set. Back cancels the placement.

A window shared between sets can change size during a swipe. `DeskWindow` keeps drawing the set
preview while the live window catches up, as long as App windows still allows the picture.
`Pictures` can keep a second size for up to four shared apps. Closing an app or protecting its
screen clears both sizes. Locking the device or running low on memory clears every preview.

`Strip` tracks the visit while we capture the outgoing windows. If you reverse the gesture, the
old capture can't send you back again. Grid and Open launches use the icon's measured bounds.
Returning from Settings or Talk starts with a fresh notification panel, so it can't replay an old exit.

In **Settings → Apps → Pause when hidden**, choose which Android app categories pause. Only games
do by default. We group unclassified apps under **Other apps**. An app's **When hidden** choice wins
until you pick **Use default** again.

`panes/KeptApps.kt` applies the same choice to the app's display and its own media sessions. A change
can pause an already hidden player. An app still visible on either display keeps running. Closing an
app also asks its player to pause, even while Undo is available.

## The phone in your pocket

In the car nobody has the phone in hand. So nothing that's pressed or said there may open something on the phone or
need an answer on it. `ProductTest` checks that. If your feature needs a permission, ask for it beforehand: add a
`CarNeed` in `onboarding/SetupNeeds.kt`, and it gets a row on the Setup page.

A new car starts with the visible phone windows if they fit. Hidden sets stay on the phone.
Until you unlock it once, the car offers Exit and keeps audio and playback controls off
(`panes/CarWhileLocked.kt`).
Apps in windows stop while the phone is locked. `panes/PhoneLock.kt` knows about that, and everything that touches an
app's window should ask it.

## Notifications, messages and calls

`BannerAccess` is the only place where the user says yes to notifications. That one yes covers alerts, calls, the next
turn, music and the assistant's messages. Music can also have separate access through Android.
You can mute an app's messages separately from calls and directions.
An app muted in an older version keeps both off.

We don't keep messages. `ShadeMessages` looks at the notifications as they are, each time somebody asks. Opening one
uses the link the app itself gave it, once. We reuse its window or open one as a tap would. If the
link fails, we say so and don't try another one. The display, window and conversation must still match.
When a call or route question is on top, Back goes to it first. A hidden reply stops listening.
Its reviewed text stays available while the same conversation can still receive it.

For a background player without a cover in its metadata, we look for a picture in the notification for that exact
media session. We only use embedded images. We never follow a link to fetch a cover.
Hold the player to choose between active sessions. A later Pause also cancels a pending Play.
The wheel, edge and assistant use the same selection. Undo can only act on the original player.

To say something nobody asked for, use `SpokenMessages.announcer`. It waits while somebody talks, listens or is on the
phone, and turns the music down. Don't play sound next to it.

## Test it

```sh
./gradlew :app:testDebugUnitTest
```

Start with [ProductTest](src/testDebug/kotlin/dev/quantumbagel/autobahn/ProductTest.kt). It runs the real Home, files,
assistant, automations and car link against a simulated car, without a device. Most changes need no more than a case
there.

To try it by hand, **Settings → About → Developer tools** in a debug build has a simulated drive and a simulated car.
The [device tests](src/androidTest/) work on the app's real data and some delete it. Read the header of
[tools/check.sh](../tools/check.sh) before you run them on your own phone.

## Things that cost us hours

- While windows move, also when somebody rearranges them by hand (`render/Arranging.kt`), the apps in them aren't laid
  out again. We only draw them elsewhere and crop them. An app gets
  its new size once, at the end, behind a picture of itself. Some apps restart when their size changes.
- In `DeskSurface`, pass its local functions on as lambdas and not as `::references`. Compose thinks that two
  references to the same function are equal, and keeps the old one with the old document.
- Android often refuses without a word. It ignores a volume change from the background, a timer for the clock app, or
  a web page for a window, unless Autobahn is in front on the unlocked phone. Look at what really happened before you
  say that it worked.
- Android's own phone app doesn't mark its notifications as calls. `PhoneCalls` and `AssistantCalls` go by the sound
  mode there.
- `HomeController` and the editors run on one worker. Don't call an editor from the main thread.
- A new library needs an entry in [licenses/index.txt](src/main/assets/licenses/index.txt), or the release check
  fails. A string or icon that nobody uses fails lint.

How it should look and talk is in [Design](../docs/DESIGN.md). What's stored and sent is in [Privacy and
security](../docs/PRIVACY_AND_SECURITY.md).
