<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:app` — Home, the dashboard and the glue

The Android app: Home on the phone, the single dashboard renderer, settings, and the adapters that connect the other
modules. See [Architecture](../docs/ARCHITECTURE.md) for who owns what, [Design](../docs/DESIGN.md) for how it looks and
talks, and [Privacy and security](../docs/PRIVACY_AND_SECURITY.md) for what's stored and sent. This page covers behavior
that crosses packages: the App windows requirement, switching apps, temporary windows and opening notifications.

Run the JVM tests with `./gradlew --offline :app:testDebugUnitTest`. Instrumented tests use the app's real data, so read
the header of [`tools/check.sh`](../tools/check.sh) before running them. The last full run was on an
[emulator, 2026-12-24](../docs/evidence/app/emulator-api37-20261224/README.md).

## App windows comes first

Home and the dashboard stay behind setup until [App windows is on](../DECISIONS.md#app-windows).
`ui/RequiredWindows.kt` checks `WindowHost.mode` and Home's state for both displays. While setup is showing,
`AutobahnApp` remembers where you were going, and `CarDashboard` shows instructions instead of composing the workspace.
Automations check too: `talk/LiveHostingExecutor.kt` makes sure App windows is available before a rule opens an app.

For crash recovery, see [safe start](../docs/DESIGN.md#when-something-fails). For first launch, Turn off and reconnection,
see the [device tests](../tools/check.sh).

## Recent apps (`ui/DesktopTasks.kt`, `ui/Workspace.kt`)

Open Overview → **Recent apps** to switch between Autobahn's own windows. Android's tasks aren't listed.

- The list has the apps in the layout, the one temporary window, and up to 12 packages you've used in a window. It keeps
  only package names, in memory: no task, picture, label, notification or way to launch.
- Choosing an app never edits the layout. The renderer enlarges an app that's already on the dashboard, and Back or Home
  returns to the arrangement. Any other app opens in the temporary window. To add it to the layout, place it there
  yourself.
- **Forget recent apps** clears the list without closing a window or changing the layout.
- The list is also cleared when Home pauses, the screen turns off, the user changes, another display takes over or the
  session ends.
- A listed app may have stopped running, so opening it can start it fresh. Autobahn requests keyboard focus, but the app
  may not get it.

## The temporary window (`guest/`)

- There's only one, with pane id 0. Each launch gets its own claim, and events from an older claim or generation are ignored.
- If the app already has a window in the phone's or the car's layout, Autobahn uses that window, so the app runs only once.
- Turn on **keep alive** in the app's profile to leave a live window running out of sight after you close it. Opening
  another temporary app replaces it. A window that never became live isn't kept.
- If another screen covers the app, its task is kept and **Back to app** sends one Back. Nothing else reaches the
  covering screen.
- If a launch isn't ready after 12 s, Autobahn offers to open the app on the phone.

## Opening a notification (`banners/`)

- Open uses the notification's own activity link, which must come from the same app and the same user. Android 10 and 11
  can't tell whether a link opens an activity, so Open isn't available there.
- The link works once, within 30 s, and only while access, the lock state and the notification itself still allow it. If
  it fails, Autobahn doesn't retry or open the app's start page instead.
- Android can accept the link without showing the right screen, or show it on another display. If an app withdraws its
  notification while it starts, open the app by hand.
- Summaries and private text have separate switches. Replying is a separate action each time.

## Checks for these parts

```sh
./gradlew --offline :app:testDebugUnitTest \
  --tests 'dev.quantumbagel.autobahn.ui.DesktopTasksTest' \
  --tests 'dev.quantumbagel.autobahn.guest.*' \
  --tests 'dev.quantumbagel.autobahn.banners.*' \
  --tests 'dev.quantumbagel.autobahn.render.RenderModelMapperTest' \
  --tests 'dev.quantumbagel.autobahn.panes.*' \
  --tests 'dev.quantumbagel.autobahn.ui.LauncherTest' \
  --tests 'dev.quantumbagel.autobahn.home.RailAndSurfacesTest' \
  --tests 'dev.quantumbagel.autobahn.display.DisplayPreferencesTest' \
  --tests 'dev.quantumbagel.autobahn.ResourceNamesTest' \
  :windows:testDebugUnitTest \
  --tests 'dev.quantumbagel.autobahn.windows.PaneMachineTest' \
  --tests 'dev.quantumbagel.autobahn.windows.ParkedPaneTest' \
  --tests 'dev.quantumbagel.autobahn.windows.InteractionGateTest' \
  --tests 'dev.quantumbagel.autobahn.windows.companion.PaneInputTest'
```

These JVM tests cover state and rules. They don't cover Compose input, Android's delivery of a notification, or which
display a task lands on.

## Still to check on a device

Use a parked, unlocked test device with a layout you can throw away. Install the debug app and the probe, and start the
companion. Don't use real accounts or messages. Record sizes in dp, display numbers, generations and counters, not
screenshots or text.

1. **Sizes.** Try about 360 × 640, 800 × 360 and 1024 × 600 dp with every rail position, no pins and four, and large text.
   Status, Back, Home and the pins must never overlap, and you must be able to reach the last recent app. In immersive,
   the controls come back from the rail edge and hide after 4 s without a new generation or display size. Touches on a
   handle must not reach the app under it.
2. **Switching leaves the layout alone.** Note the revision, pins and Undo. Switch between two embedded apps and a
   temporary one from Overview, the rail and the expanded view. Check that the document and Undo haven't changed, and that
   each app has one row and one display.
3. **Focus and keep-alive.** Turn keep alive on, count probe taps, close it and reopen it. The display, generation and counter
   should be the same. Type one character into each of two apps. Cover the probe with its own app info, then tap Back to
   app. Repeat with keep alive off, after another temporary app, and after the companion is gone.
4. **Session cleanup.** Pause Home, lock, change user, disconnect and restart the process, one at a time. No old history or action
   should come back. Then lock the device or turn off notification access during a touch, a switch and a pending
   notification. Nothing should open late.
5. **A real notification** (Android 12+). Allow notifications for the probe. In Autobahn, turn on **Show banners on Home**;
   in Android's Notification access settings, allow **Autobahn Home banners**. In the probe, tap **Post test message in 8
   seconds**, return to Home, and open the notification within 60 s. The marker must say **Thread 42** and the display
   number of the intended window, or 0 for the phone. Repeat with the probe already in a window, with only tiles, and with
   a kept window. Then dismiss, repost, mute, turn off access and lock while it starts. Put the permissions and layout back
   when you're done.
6. **Endurance.** Do 100 rounds of open, resize, swap, close and restore at each size, then leave it connected for hours.
   Every tenth round and at rest, record memory, threads, open files, frame gaps, heat and failures. The acceptance
   scenarios are in [STATUS.md](../STATUS.md#acceptance-tests).
