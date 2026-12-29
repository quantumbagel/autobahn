<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:app` — Home, the dashboard and the glue

The Android app: Home on the phone, the single dashboard renderer, settings, and the adapters that connect the other
modules. See [Architecture](../docs/ARCHITECTURE.md) for who owns what, [Design](../docs/DESIGN.md) for how it looks and
talks, and [Privacy and security](../docs/PRIVACY_AND_SECURITY.md) for what's stored and sent. This page covers behavior
that crosses packages: the App windows requirement, switching apps, temporary windows and opening notifications.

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
| `panes/`, `guest/`, `banners/`                    | Hosted apps, temporary windows, notifications and replies                     |
| `carlink/`, `drive/`, `display/`                  | Projection sessions, vehicle signals and policy adapters, display preferences |
| `talk/`, `places/`, `media/`, `clock/`            | Assistant and automation adapters, navigation, media sessions and time        |
| `onboarding/`, `settings/`, `prefs/`, `mounted/`  | First run, settings pages, stored preferences and starting on power           |
| `profiles/`                                       | Layout sharing, backups and restore                                           |
| `tiles/`, `extensions/`, `examples/tirepressure/` | Tile renderers, extension registration and a worked example                   |

[res/](src/main/res/) holds icons, strings, themes and Android XML configuration. [src/debug/](src/debug/) adds
Developer tools. [src/test/](src/test/) contains local tests and reusable fixtures; [src/testDebug/](src/testDebug/)
adds simulated-car flows including [ProductTest](src/testDebug/kotlin/dev/quantumbagel/autobahn/ProductTest.kt).
The [device scenarios](src/androidTest/) are separate.

## App windows comes first

Home and the dashboard stay behind setup until [App windows is on](../DECISIONS.md#app-windows).
`ui/RequiredWindows.kt` checks `WindowHost.mode` and Home's state for both displays. While setup is showing,
`AutobahnApp` remembers where you were going, and `CarDashboard` shows instructions instead of composing the workspace.
Automations check too: `talk/LiveHostingExecutor.kt` makes sure App windows is available before a rule opens an app.

For crash recovery, see [safe start](../docs/DESIGN.md#when-something-fails). For first launch, Turn off and reconnection,
see the [device tests](../tools/check.sh).

## Dividers

Drag the grip between windows or flick it toward a share. Catch it to change direction. A tap opens step buttons;
two taps balance the windows. Arrow keys step, Shift makes a smaller step and Home and End reach the limits.

`ArrangeGestures` owns one motion per dashboard. `DividerProjection` uses two solver results to interpolate the pane
and grip edges at draw time, leaving the measured windows alone. `DividerControl` projects 160 ms ahead and chooses
one third, 40%, half, 60% or two thirds, clamped to `DividerSpans`. A 40 dp asymptotic resistance applies outside the
span. The critically damped spring (20 radians/s) starts with the release velocity. At rest, the dashboard asks its
own hosted views for resize covers and sends one edit. A down before submission cancels that landing. A later down
can start the next drag while the previous save or resize finishes.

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
